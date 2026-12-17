package ai.generativearchitects.slay400.gateway.server;

import ai.generativearchitects.slay400.gateway.config.ManagementConfig;
import ai.generativearchitects.slay400.gateway.call.OpenBackend;
import ai.generativearchitects.slay400.gateway.load.TlsWatcher;
import ai.generativearchitects.slay400.gateway.metrics.Metrics;
import ai.generativearchitects.slay400.gateway.tls.TlsMaterial;
import io.helidon.common.tls.Tls;
import io.helidon.webserver.ListenerConfig;
import io.helidon.webserver.WebServerConfig;
import ai.generativearchitects.slay400.gateway.load.Started;
import ai.generativearchitects.slay400.gateway.pipeline.ClientGoneException;
import ai.generativearchitects.slay400.gateway.pipeline.Gateway;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeRequest;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeResponse;
import ai.generativearchitects.slay400.http.ProblemDetails;
import ai.generativearchitects.slay400.http.ProblemKind;
import io.helidon.common.uri.UriQuery;
import io.helidon.http.DirectHandler;
import io.helidon.http.Header;
import io.helidon.http.HeaderNames;
import io.helidon.http.Status;
import io.helidon.webserver.WebServer;
import io.helidon.webserver.http1.Http1Config;
import io.helidon.webserver.http.DirectHandlers;
import io.helidon.webserver.http.ServerRequest;
import io.helidon.webserver.http.ServerResponse;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The Helidon adapter: it turns a Helidon request into a {@link RuntimeRequest}, hands it to the {@link Gateway}, and sends the
 * answer. Requests are handled on virtual threads, which is Helidon's default.
 *
 * <p>Errors that Helidon raises before a request reaches the pipeline (a bad request line, a request it refuses at transport
 * level, an internal error) are given the same shape: a problem body with the headers of every response.
 */
public final class HelidonServer {

    private HelidonServer() {
    }

    /**
     * How long a listener that stops waits for the requests in flight to finish: 5 seconds, so that a stop on SIGTERM ends well
     * within the 10 seconds a container is given by default (kickoff 08).
     */
    static final java.time.Duration SHUTDOWN_GRACE = java.time.Duration.ofSeconds(5);

    /** The name of the management listener's socket. */
    static final String MANAGEMENT = "management";

    /** Starts the listeners of the configuration, with the {@link ServerLimits#DEFAULTS}. */
    public static WebServer start(Started started) {
        return start(started, ServerLimits.DEFAULTS);
    }

    /**
     * Starts the API listener on the address and port of the configuration, with TLS when {@code server.tls} is set, and the
     * management listener unless its port is 0 (kickoff 08). Both have these limits. The management listener answers the health
     * paths only; it never serves an operation. A new certificate and key taken by the {@link TlsWatcher} replace those of the
     * API listener for new connections.
     */
    static WebServer start(Started started, ServerLimits limits) {
        Gateway gateway = started.gateway();
        // Without Helidon's own shutdown hook: the JVM runs hooks at the same time, so with two of them the listeners could begin to
        // close before readiness is cleared. The gateway's hook (Main) is the one stop, through stop() below (review of PR #13).
        WebServerConfig.Builder builder = WebServer.builder().shutdownHook(false);
        listener(builder, limits, gateway, true)
                .host(started.config().address())
                .port(started.config().port())
                .routing(routing -> routing.any((req, res) -> handle(gateway, limits, req, res)));
        started.tls().ifPresent(watcher -> builder.tls(tls(watcher.current())));
        ManagementConfig management = started.config().management();
        if (management.enabled()) {
            builder.putSocket(MANAGEMENT, socket -> listener(socket, limits, gateway, false).host(management.address()).port(management.port()));
            builder.routing(MANAGEMENT, routing -> routing.any((req, res) -> management(started, limits, req, res)));
        }
        WebServer server = builder.build().start();
        started.tls().ifPresent(watcher -> watcher.onChange(material -> server.reloadTls(tls(material))));
        // start() returns once every listener has started: the API listener now accepts connections, so /health/ready may say so
        // (kickoff 11). Before this line it answers 503, also on a management listener that was up first.
        gateway.ready(true);
        return server;
    }

    /**
     * Stops: {@code /health/ready} answers 503 from the first moment, so that a probe stops sending traffic, then the listeners stop
     * taking connections and the requests in flight get {@link #SHUTDOWN_GRACE} to finish (kickoff 11).
     */
    public static void stop(WebServer server, Gateway gateway) {
        gateway.ready(false);
        server.stop();
    }

    /** The TLS of the API listener: this certificate and key, TLS 1.3 and 1.2 only, the JDK's cipher suites, no client certificate. */
    static Tls tls(TlsMaterial material) {
        // Key and chain rather than a ready context: Helidon builds its context with a key manager it can replace in a running
        // listener, which a context given to it it cannot.
        return Tls.builder().privateKey(material.privateKey()).privateKeyCertChain(material.certificateChain()).enabledProtocols(TlsMaterial.PROTOCOLS)
                .build();
    }

    /** What both listeners have: the limits, HTTP/1 only, and the problem bodies of what Helidon answers by itself. */
    /**
     * {@code counted}: whether what this listener refuses by itself is counted in the metrics; true for the API listener, false for
     * the management listener, whose requests are no requests of the API (decision 157).
     */
    private static <B extends ListenerConfig.BuilderBase<B, ?>> B listener(B builder, ServerLimits limits, Gateway gateway, boolean counted) {
        return builder
                .maxPayloadSize(limits.maxPayloadBytes())
                .maxTcpConnections(limits.maxConnections())
                .idleConnectionTimeout(limits.idleTimeout())
                .idleConnectionPeriod(limits.idleCheckPeriod())
                // Helidon 4.5.7 declares this option but does not apply it to accepted connections; set so that it applies if it
                // ever does. The body has its own deadline, below.
                .connectionOptions(options -> options.readTimeout(limits.readTimeout()))
                // The only protocol is HTTP/1 with these limits. A second, discovered one would make Helidon close a malformed
                // request line without an answer instead of answering it 400.
                .protocolsDiscoverServices(false)
                .addProtocol(Http1Config.builder().maxPrologueLength(limits.maxRequestLineBytes()).maxHeadersSize(limits.maxHeadersBytes()).build())
                .directHandlers(directHandlers(gateway, counted))
                // Helidon passes the message of what it refuses to the direct handler only with includeEntity; it is how the handler
                // tells headers over the limit (Header size exceeded) from another bad request, to answer them 431 (kickoff 11, A3).
                // The handler never puts that message in an answer: the body is the gateway's problem body.
                .errorHandling(handling -> handling.includeEntity(true))
                .shutdownGracePeriod(SHUTDOWN_GRACE);
    }

    /** The content type of {@code /metrics}: the Prometheus text exposition format 0.0.4 (kickoff 11, Part B). */
    static final String METRICS_CONTENT_TYPE = "text/plain; version=0.0.4";

    /**
     * The management listener: the health paths, through the pipeline as on the API listener; {@code /metrics}, also while the
     * gateway is not ready; anything else is 404.
     */
    private static void management(Started started, ServerLimits limits, ServerRequest req, ServerResponse res) {
        Gateway gateway = started.gateway();
        String path = req.prologue().uriPath().rawPath();
        if (path.equals("/health/live") || path.equals("/health/ready")) {
            handle(gateway, limits, req, res);
            return;
        }
        if (path.equals("/metrics")) {
            metrics(started, req, res);
            return;
        }
        String correlationId = UUID.randomUUID().toString();
        ProblemDetails problem = ProblemDetails.of(ProblemKind.NOT_FOUND, "");
        gateway.refused(req.prologue().method().text(), problem.status(), correlationId, slug(problem.type()), false);
        res.status(Status.create(problem.status()));
        res.header("X-Content-Type-Options", "nosniff");
        res.header("Cache-Control", "no-store");
        res.header(Gateway.CORRELATION_HEADER, correlationId);
        res.header(HeaderNames.CONTENT_TYPE.defaultCase(), ProblemDetails.CONTENT_TYPE);
        res.send(problem.withContext("", "", correlationId).toJson());
    }

    /**
     * {@code GET /metrics}: 200 with the metrics in the text format; any other method is 405 with {@code Allow: GET}. The read takes
     * what only its moment knows, the set served, readiness, the pools and the certificate, and takes no lock a request waits for.
     */
    private static void metrics(Started started, ServerRequest req, ServerResponse res) {
        Gateway gateway = started.gateway();
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (Header header : req.headers()) {
            headers.computeIfAbsent(header.name(), name -> new ArrayList<>()).addAll(header.allValues());
        }
        String correlationId = Gateway.correlationId(headers);
        String method = req.prologue().method().text();
        res.header("X-Content-Type-Options", "nosniff");
        res.header("Cache-Control", "no-store");
        res.header(Gateway.CORRELATION_HEADER, correlationId);
        if (!method.equals("GET")) {
            ProblemDetails problem = ProblemDetails.of(ProblemKind.METHOD_NOT_ALLOWED, "");
            gateway.refused(method, problem.status(), correlationId, slug(problem.type()), false);
            res.status(Status.create(problem.status()));
            res.header("Allow", "GET");
            res.header(HeaderNames.CONTENT_TYPE.defaultCase(), ProblemDetails.CONTENT_TYPE);
            res.send(problem.withContext("", "", correlationId).toJson());
            return;
        }
        List<Metrics.PoolGauge> pools = new ArrayList<>();
        for (OpenBackend backend : started.backends()) {
            if (backend instanceof Metrics.PoolGauge pool) {
                pools.add(pool);
            }
        }
        String text = gateway.metrics().render(new Metrics.Snapshot(gateway.served(), gateway.ready(), pools,
                started.tls().map(watcher -> watcher.current().notAfter())));
        gateway.answered(method, 200, correlationId);
        res.status(Status.OK_200);
        res.header(HeaderNames.CONTENT_TYPE.defaultCase(), METRICS_CONTENT_TYPE);
        res.send(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void handle(Gateway gateway, ServerLimits limits, ServerRequest req, ServerResponse res) {
        String path = req.prologue().uriPath().rawPath();
        UriQuery query = req.query();
        Map<String, List<String>> queryValues = new LinkedHashMap<>();
        for (String name : query.names()) {
            queryValues.put(name, query.all(name));
        }
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (Header header : req.headers()) {
            headers.computeIfAbsent(header.name(), name -> new ArrayList<>()).addAll(header.allValues());
        }
        Optional<String> contentType = req.headers().first(HeaderNames.CONTENT_TYPE);
        RuntimeResponse response = gateway.handle(new RuntimeRequest(req.prologue().method().text(), path, queryValues, headers, contentType,
                () -> readBody(req, gateway.maxBodyBytes(), limits.readTimeout())));
        res.status(Status.create(response.status()));
        response.headers().forEach(res::header);
        response.contentType().ifPresent(type -> res.header(HeaderNames.CONTENT_TYPE.defaultCase(), type));
        byte[] body = response.body();
        if (req.prologue().method().text().equals("HEAD") && body.length > 0) {
            // No body, and the length of the one a GET would send, as a HEAD answer says.
            res.header(HeaderNames.CONTENT_LENGTH, String.valueOf(body.length));
            res.send();
        } else if (body.length == 0) {
            res.send();
        } else {
            res.send(body);
        }
    }

    /**
     * Reads at most {@code max + 1} bytes: one more than the limit is enough to know that the body is over it. The whole body must
     * arrive within {@code deadline}. The bytes are read on a virtual thread of their own; when the deadline passes, that thread is
     * interrupted, which closes the connection. A connection that ends, or a body that does not arrive in time, is
     * {@link ClientGoneException}.
     */
    static byte[] readBody(ServerRequest req, int max, Duration deadline) {
        return readWithDeadline(() -> {
            try (InputStream in = req.content().inputStream()) {
                return in.readNBytes(max + 1);
            }
        }, deadline);
    }

    /** Runs a blocking read on a virtual thread of its own and waits for it at most {@code deadline}. */
    static byte[] readWithDeadline(Callable<byte[]> read, Duration deadline) {
        FutureTask<byte[]> task = new FutureTask<>(read);
        Thread reader = Thread.ofVirtual().name("body-reader").start(task);
        try {
            return task.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            reader.interrupt();
            throw new ClientGoneException();
        } catch (ExecutionException e) {
            // Helidon reports a connection that ended as InsufficientDataAvailableException, other failures as I/O errors.
            throw new ClientGoneException();
        } catch (InterruptedException e) {
            reader.interrupt();
            Thread.currentThread().interrupt();
            throw new ClientGoneException();
        }
    }

    /**
     * What Helidon 4.5.7 reports, as the message of a {@code BAD_REQUEST}, for headers over the limit. It has no event type or
     * status of its own for them; this message, thrown by its header parser, is the one sign (kickoff 11, A3). A test pins it, so
     * that a Helidon that words it otherwise fails the build instead of answering 400 again.
     */
    static final String HEADERS_TOO_LARGE = "Header size exceeded";

    /**
     * The status of what Helidon answers by itself: its own, but 431 for headers over the limit, and 500 for anything that is not
     * an error status.
     */
    static int status(DirectHandler.EventType type, int status, String message) {
        if (type == DirectHandler.EventType.BAD_REQUEST && message != null && message.contains(HEADERS_TOO_LARGE)) {
            return 431;
        }
        return status >= 400 && status < 600 ? status : 500;
    }

    /**
     * The correlation id of a request that Helidon refused by itself. Only a body over the limit (413) comes after headers read
     * within their limits, so only there is the caller's {@code X-Correlation-Id} taken, with the rule of the pipeline; a request
     * line or headers over the limit (414, 431) get one the gateway makes.
     */
    static String correlationId(int status, DirectHandler.TransportRequest request) {
        if (status != 413) {
            return UUID.randomUUID().toString();
        }
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (Header header : request.headers()) {
            headers.computeIfAbsent(header.name(), name -> new ArrayList<>()).addAll(header.allValues());
        }
        return Gateway.correlationId(headers);
    }

    /** The status of an answer, with its reason phrase: Helidon 4.5.7 has none for 431, which is RFC 6585's. */
    static Status httpStatus(int code) {
        return code == 431 ? Status.create(431, "Request Header Fields Too Large") : Status.create(code);
    }

    /** Problem bodies, and an access line without tenant, for what Helidon answers by itself. */
    private static DirectHandlers directHandlers(Gateway gateway, boolean counted) {
        DirectHandler handler = (request, type, status, responseHeaders, message) -> {
            int code = status(type, status.code(), message);
            ProblemDetails problem = ProblemKind.forStatus(code).map(kind -> ProblemDetails.of(kind, ""))
                    .orElseGet(() -> ProblemDetails.of(code, status.reasonPhrase(), ""));
            String correlationId = correlationId(code, request);
            responseHeaders.set(HeaderNames.CONTENT_TYPE, ProblemDetails.CONTENT_TYPE);
            responseHeaders.set(HeaderNames.create("X-Content-Type-Options"), "nosniff");
            responseHeaders.set(HeaderNames.CACHE_CONTROL, "no-store");
            responseHeaders.set(HeaderNames.create(Gateway.CORRELATION_HEADER), correlationId);
            gateway.refused(request.method(), problem.status(), correlationId, slug(problem.type()), counted);
            return DirectHandler.TransportResponse.builder()
                    .status(httpStatus(problem.status()))
                    .headers(responseHeaders)
                    .entity(problem.withContext("", "", correlationId).toJson())
                    .keepAlive(type.keepAlive())
                    .build();
        };
        DirectHandlers.Builder builder = DirectHandlers.builder();
        for (DirectHandler.EventType type : DirectHandler.EventType.values()) {
            builder.addHandler(type, handler);
        }
        return builder.build();
    }

    /** The last segment of a problem type, or the type itself when it is {@code about:blank}. */
    static String slug(String type) {
        return type.substring(type.lastIndexOf('/') + 1);
    }
}
