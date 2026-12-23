package ai.generativearchitects.slay400.gateway.pipeline;

import ai.generativearchitects.slay400.gateway.call.CallContext;
import ai.generativearchitects.slay400.gateway.call.CallOutcome;
import ai.generativearchitects.slay400.gateway.log.LogFields;
import ai.generativearchitects.slay400.gateway.metrics.Metrics;
import ai.generativearchitects.slay400.http.HttpBinding;
import ai.generativearchitects.slay400.http.ProblemDetails;
import ai.generativearchitects.slay400.http.ProblemKind;
import ai.generativearchitects.slay400.http.ReadLimits;
import ai.generativearchitects.slay400.http.RequestParts;
import ai.generativearchitects.slay400.http.RequestResult;
import ai.generativearchitects.slay400.http.RouteMatch;
import ai.generativearchitects.slay400.pcml.api.HttpMethod;
import ai.generativearchitects.slay400.pcml.codec.ApiValue;
import ai.generativearchitects.slay400.pcml.codec.DecodeResult;
import ai.generativearchitects.slay400.pcml.codec.EncodeResult;
import ai.generativearchitects.slay400.pcml.codec.ValueProblem;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A gateway that has started: the request pipeline over what the start loaded. It has no HTTP type; the server adapter turns
 * its own requests into {@link RuntimeRequest} and sends the {@link RuntimeResponse}.
 *
 * <p>For {@code /{tenant}/{environment}/<path>}: tenant and environment (404), route (404, or 405 with {@code Allow}), request
 * (400), encoding (400), call (503, 504, or 502), decoding (502), business error (the mapped status), response. Every error
 * body is {@code application/problem+json}. An exception nobody expected is a 500 with no detail from the exception, and is
 * logged with its stack trace. {@link #handle} never throws.
 *
 * <p>The gateway serves one {@link ServedSet} at a time, behind one reference. A request reads it once, when it arrives, and is
 * served entirely by that set: route, codec, layout and mock. {@link #serve} switches to another set at once; requests in
 * flight finish on the set they started with, and none waits for a switch (kickoff 07).
 */
public final class Gateway {

    /** The header that carries the correlation id, in both directions. */
    public static final String CORRELATION_HEADER = "X-Correlation-Id";

    /** The code of the codec for a response over the limit of its bundle. */
    static final String RESPONSE_LIMIT = "VAL104";

    /** The problem recorded in the access line when the client went away while its body was read. */
    public static final String CLIENT_GONE = "client-gone";

    private static final System.Logger LOG = System.getLogger("slay400.gateway");
    private static final Pattern CORRELATION = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final byte[] HEALTH_BODY = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);

    private volatile ServedSet current;
    private volatile boolean ready;
    private final Metrics metrics;
    private final ReadLimits limits;
    private final Consumer<String> accessLog;

    /**
     * @param served    what the gateway serves first
     * @param limits    what a request body may be
     * @param accessLog receives the one JSON line of every request
     */
    public Gateway(ServedSet served, ReadLimits limits, Consumer<String> accessLog) {
        this(served, limits, accessLog, new Metrics());
    }

    /**
     * @param served    what the gateway serves first
     * @param limits    what a request body may be
     * @param accessLog receives the one JSON line of every request
     * @param metrics   where every request and call is counted
     */
    public Gateway(ServedSet served, ReadLimits limits, Consumer<String> accessLog, Metrics metrics) {
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.current = Objects.requireNonNull(served, "served");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.accessLog = Objects.requireNonNull(accessLog, "accessLog");
    }

    /**
     * A gateway over tenants of no named bundle, for tests.
     *
     * @param tenants   the tenants by name
     * @param limits    what a request body may be
     * @param accessLog receives the one JSON line of every request
     */
    public Gateway(Map<String, TenantRuntime> tenants, ReadLimits limits, Consumer<String> accessLog) {
        this(new ServedSet(tenants, List.of()), limits, accessLog);
    }

    /** Where every request and call is counted (kickoff 11, Part B). */
    public Metrics metrics() {
        return metrics;
    }

    /** The set served now. */
    public ServedSet served() {
        return current;
    }

    /** Serves another set from now on: requests that arrive after this call are served by it. */
    public void serve(ServedSet next) {
        current = Objects.requireNonNull(next, "next");
    }

    /**
     * Whether {@code /health/ready} answers 200 (kickoff 11). The server sets it once the API listener accepts connections, and
     * clears it when a stop begins; until then, and from then on, the answer is 503. A gateway always serves a set of bundles, so
     * that is not a condition of its own. A refused reload does not change it.
     */
    public void ready(boolean ready) {
        this.ready = ready;
    }

    /** Whether {@code /health/ready} answers 200 now. */
    public boolean ready() {
        return ready;
    }

    /** The largest request body, in bytes; a reader of the body reads at most this plus one. */
    public int maxBodyBytes() {
        return limits.maxBodyBytes();
    }

    /** The limits applied to a request body. */
    public ReadLimits limits() {
        return limits;
    }

    /** Handles a request. Never throws. */
    public RuntimeResponse handle(RuntimeRequest request) {
        long started = System.nanoTime();
        Instant time = Instant.now();
        String correlationId = correlationId(request.headers());
        Trace trace = new Trace();
        RuntimeResponse response;
        // The set is read once: what is counted and what is answered come from the same one.
        ServedSet set = current;
        // The health checks are not requests of the API (decision 157): they keep their access line and are counted nowhere. Nor
        // are the descriptions of the APIs, which the gateway publishes about itself (kickoff 16).
        boolean counted = !isHealth(request.rawPath()) && !isDescription(set, request.rawPath());
        if (counted) {
            metrics.enter();
        }
        try {
            response = process(set, request, correlationId, trace);
        } catch (ClientGoneException e) {
            // Nobody receives this answer; the access line still records the request.
            LOG.log(System.Logger.Level.INFO, "The client went away while its body was read", fields(trace, correlationId));
            trace.problems.clear();
            trace.problems.add(CLIENT_GONE);
            response = problem(ProblemDetails.of(ProblemKind.REQUEST_INVALID, ""), trace, correlationId, Map.of());
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
            LOG.log(System.Logger.Level.ERROR, "Unexpected error", fields(trace, correlationId).thrown(e));
            trace.problems.clear();
            trace.problems.add(ProblemKind.INTERNAL_ERROR.type().substring(ProblemKind.INTERNAL_ERROR.type().lastIndexOf('/') + 1));
            response = problem(ProblemDetails.of(ProblemKind.INTERNAL_ERROR, ""), trace, correlationId, Map.of());
        }
        long nanos = System.nanoTime() - started;
        if (counted) {
            metrics.leave();
            // Labels only from what was matched in the configuration and the bundles; empty otherwise, never from the request.
            metrics.request(label(trace.tenant), label(trace.environment), label(trace.operationId), response.status(), nanos,
                    trace.requestBytes, response.bodyLength());
        }
        long millis = nanos / 1_000_000;
        access(new AccessRecord(time, Optional.ofNullable(trace.tenant), Optional.ofNullable(trace.environment),
                Optional.ofNullable(trace.operationId), method(request.method()), Optional.ofNullable(trace.route), Optional.ofNullable(trace.bundle),
                Optional.ofNullable(trace.bundleVersion), response.status(), millis,
                correlationId, trace.problems));
        return response;
    }

    /**
     * Writes the access line of a request that the server refused before it reached the pipeline (a malformed request line,
     * headers over the limit, a body declared over the server's limit). The line has no tenant, environment, operation or
     * route, since none was resolved, and a duration of 0, since the server does not say when the request began. Never throws.
     *
     * @param method        the method as the server read it, possibly empty; logged only if the gateway serves it
     * @param status        the status of the answer
     * @param correlationId the correlation id of the answer
     * @param problem       the slug of the problem type of the answer, or {@code about:blank}
     */
    public void refused(String method, int status, String correlationId, String problem) {
        refused(method, status, correlationId, problem, true);
    }

    /**
     * As {@link #refused(String, int, String, String)}; {@code counted} is false for what the management listener answers, which
     * is no request of the API and is counted nowhere (decision 157).
     */
    public void refused(String method, int status, String correlationId, String problem, boolean counted) {
        if (counted) {
            metrics.outside(status);
        }
        try {
            access(new AccessRecord(Instant.now(), Optional.empty(), Optional.empty(), Optional.empty(), method(method == null ? "" : method),
                    Optional.empty(), status, 0, correlationId, List.of(problem)));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "The access log failed", e);
        }
    }

    /**
     * Writes the access line of a request answered outside the pipeline without a problem, such as a read of {@code /metrics}
     * on the management listener. It is no request of the API and is counted nowhere (decision 157). Never throws.
     */
    public void answered(String method, int status, String correlationId) {
        try {
            access(new AccessRecord(Instant.now(), Optional.empty(), Optional.empty(), Optional.empty(), method(method == null ? "" : method),
                    Optional.empty(), status, 0, correlationId, List.of()));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "The access log failed", e);
        }
    }

    private void access(AccessRecord record) {
        try {
            accessLog.accept(record.toJson());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.ERROR, "The access log failed", e);
        }
    }

    /**
     * Whether a request is for the descriptions of the APIs: its tenant and environment exist, the tenant publishes them, and the
     * address after those begins with the reserved segment. Anything else, including these addresses while the switch is off, is
     * an ordinary request.
     */
    static boolean isDescription(ServedSet set, String path) {
        String[] parts = path.startsWith("/") ? path.substring(1).split("/", 3) : new String[0];
        if (parts.length != 3) {
            return false;
        }
        TenantRuntime tenant = set.tenants().get(parts[0]);
        return tenant != null && tenant.descriptions().isPresent() && tenant.environments().containsKey(parts[1])
                && ReservedSegments.isReservedAddress("/" + parts[2]);
    }

    /** Whether a path is one of the health checks, which are answered on both listeners and counted nowhere. */
    static boolean isHealth(String path) {
        return path.equals("/health/live") || path.equals("/health/ready");
    }

    private static String label(String value) {
        return value == null ? "" : value;
    }

    /** The fields of a log record about this request: what the pipeline knows of it so far. */
    private static LogFields fields(Trace trace, String correlationId) {
        return LogFields.request(correlationId).tenant(trace.tenant).environment(trace.environment).operation(trace.operationId);
    }

    private static final class Trace {
        String tenant;
        String environment;
        String operationId;
        String route;
        String bundle;
        String bundleVersion;
        /** The bytes of the body of the request that were read; 0 while none was. */
        long requestBytes;
        final List<String> problems = new ArrayList<>();
    }

    private RuntimeResponse process(ServedSet set, RuntimeRequest request, String correlationId, Trace trace) {
        Map<String, TenantRuntime> tenants = set.tenants();
        String path = request.rawPath();
        if (path.equals("/health/live") || path.equals("/health/ready")) {
            return health(request, correlationId);
        }
        // /{tenant}/{environment}/<rest>
        String[] parts = path.startsWith("/") ? path.substring(1).split("/", 3) : new String[0];
        TenantRuntime tenant = parts.length >= 2 ? tenants.get(parts[0]) : null;
        EnvironmentRuntime environment = tenant == null ? null : tenant.environments().get(parts[1]);
        if (environment == null) {
            return problem(ProblemDetails.of(ProblemKind.NOT_FOUND, ""), trace, correlationId, Map.of());
        }
        trace.tenant = tenant.name();
        trace.environment = environment.name();
        String rest = parts.length == 3 ? "/" + parts[2] : "";
        if (ReservedSegments.isReservedAddress(rest)) {
            // The gateway's own address, whatever the switch says and whatever a route with a placeholder could take for it.
            return describe(tenant, rest, request, trace, correlationId);
        }
        Optional<HttpMethod> method = parse(request.method());
        if (method.isEmpty()) {
            Set<HttpMethod> served = served(tenant, rest);
            return served.isEmpty() ? problem(ProblemDetails.of(ProblemKind.NOT_FOUND, ""), trace, correlationId, Map.of())
                    : notAllowed(served, trace, correlationId);
        }
        RouteMatch match = tenant.routes().match(method.get(), rest);
        if (match instanceof RouteMatch.MethodNotAllowed notAllowed) {
            return notAllowed(notAllowed.allowed(), trace, correlationId);
        }
        if (!(match instanceof RouteMatch.Found found)) {
            return problem(ProblemDetails.of(ProblemKind.NOT_FOUND, ""), trace, correlationId, Map.of());
        }
        CompiledOperation compiled = tenant.operations().get(found.operation());
        trace.operationId = found.operation().id();
        trace.route = found.operation().route();
        if (!compiled.bundle().isEmpty()) {
            trace.bundle = compiled.bundle();
            trace.bundleVersion = compiled.bundleVersion();
        }

        byte[] body = request.body().get();
        trace.requestBytes = body.length;
        RequestResult read = compiled.binding().readRequest(
                new RequestParts(found.pathParameters(), request.query(), request.headers(), request.contentType(), body));
        if (read.values().isEmpty()) {
            return invalid(read.problems(), trace, correlationId);
        }
        Map<String, String> injected = environment.injected().getOrDefault(found.operation(), Map.of());
        EncodeResult encoded = compiled.codec().encode(read.values().get(), injected);
        if (encoded.parameters().isEmpty()) {
            return invalid(encoded.problems(), trace, correlationId);
        }
        long callStarted = System.nanoTime();
        CallOutcome outcome = environment.caller().call(new CallContext(tenant.name(), environment.name(), correlationId),
                found.operation(), encoded.parameters().get());
        long callNanos = System.nanoTime() - callStarted;
        switch (outcome) {
            case CallOutcome.Unavailable ignored -> {
                metrics.call(tenant.name(), environment.name(), environment.backend(), Metrics.CallOutcome.CONNECTION, callNanos);
                return kind(ProblemKind.UNAVAILABLE, trace, correlationId);
            }
            case CallOutcome.TimedOut ignored -> {
                metrics.call(tenant.name(), environment.name(), environment.backend(), Metrics.CallOutcome.TIMEOUT, callNanos);
                return kind(ProblemKind.TIMEOUT, trace, correlationId);
            }
            case CallOutcome.Failed failed -> {
                metrics.call(tenant.name(), environment.name(), environment.backend(), Metrics.CallOutcome.OTHER, callNanos);
                LOG.log(System.Logger.Level.WARNING, "Program call failed: " + failed.reason(), fields(trace, correlationId));
                return kind(ProblemKind.PROGRAM_CALL_FAILED, trace, correlationId);
            }
            case CallOutcome.Returned returned -> {
                DecodeResult decoded = compiled.codec().decode(returned.output());
                metrics.call(tenant.name(), environment.name(), environment.backend(),
                        decoded.error().isPresent() ? Metrics.CallOutcome.PROGRAM_ERROR : Metrics.CallOutcome.OK, callNanos);
                if (!decoded.problems().isEmpty()) {
                    decoded.problems().forEach(p -> trace.problems.add(p.code()));
                    if (decoded.problems().stream().anyMatch(p -> p.code().equals(RESPONSE_LIMIT))) {
                        LOG.log(System.Logger.Level.WARNING, "The response has more values than the limit of " + compiled.maxResponseValues() + " of its bundle",
                                fields(trace, correlationId).code(RESPONSE_LIMIT));
                        // A type of its own (decision 158): the client can ask for less. The detail names no value and no limit.
                        return problem(ProblemDetails.of(ProblemKind.RESPONSE_TOO_LARGE, "The response has more values than the API allows."),
                                trace, correlationId, Map.of());
                    }
                    return problem(ProblemDetails.of(ProblemKind.PROGRAM_CALL_FAILED, "The program returned data that the API cannot represent."),
                            trace, correlationId, Map.of());
                }
                if (decoded.error().isPresent()) {
                    trace.problems.add("program-error");
                    return problem(ProblemDetails.forBusinessError(decoded.error().get()), trace, correlationId, Map.of());
                }
                Map<String, ApiValue> values = decoded.response().orElse(Map.of());
                HttpBinding.Success success = compiled.binding().success();
                byte[] json = success.contentType().isPresent() ? compiled.binding().writeResponse(values) : new byte[0];
                return new RuntimeResponse(success.status(), common(correlationId, Map.of()), success.contentType(), json);
            }
        }
    }

    /**
     * {@code /{tenant}/{environment}/openapi}: the listing of the APIs and their documents, from the snapshot the routes come from.
     * No backend is touched. An address that does not exist is 404 whatever the method; one that does, with another method than
     * GET or HEAD, is 405; the switch off makes all of them 404.
     */
    private RuntimeResponse describe(TenantRuntime tenant, String rest, RuntimeRequest request, Trace trace, String correlationId) {
        if (tenant.descriptions().isEmpty()) {
            return problem(ProblemDetails.of(ProblemKind.NOT_FOUND, ""), trace, correlationId, Map.of());
        }
        TenantDescriptions descriptions = tenant.descriptions().get();
        ApiDescriptions.Target target = ApiDescriptions.target(rest, descriptions);
        if (target instanceof ApiDescriptions.UnknownTarget) {
            return problem(ProblemDetails.of(ProblemKind.NOT_FOUND, ""), trace, correlationId, Map.of());
        }
        if (!request.method().equals("GET") && !request.method().equals("HEAD")) {
            return problem(ProblemDetails.of(ProblemKind.METHOD_NOT_ALLOWED, ""), trace, correlationId, Map.of("Allow", ApiDescriptions.ALLOW));
        }
        String environment = trace.environment;
        byte[] body;
        String type;
        String etag;
        Map<String, String> extra = new LinkedHashMap<>();
        if (target instanceof ApiDescriptions.DocumentTarget document) {
            body = ApiDescriptions.document(tenant.name(), environment, document.api());
            type = ApiDescriptions.DOCUMENT_TYPE;
            etag = ApiDescriptions.etag(descriptions, tenant.name(), environment, "document:" + document.api().bundle() + "/" + document.api().name());
        } else {
            ApiDescriptions.Listing listing = ApiDescriptions.listing(tenant.name(), environment, descriptions);
            boolean html = ApiDescriptions.negotiate(ApiDescriptions.header(request.headers(), "Accept")) == ApiDescriptions.Form.HTML;
            body = html ? ApiDescriptions.html(listing) : ApiDescriptions.json(listing);
            type = html ? ApiDescriptions.HTML_TYPE : ApiDescriptions.JSON_TYPE;
            etag = ApiDescriptions.etag(descriptions, tenant.name(), environment, html ? "html" : "json");
            extra.put("Vary", "Accept");
        }
        extra.put("ETag", etag);
        extra.put("Cache-Control", "no-cache");
        if (ApiDescriptions.notModified(ApiDescriptions.header(request.headers(), "If-None-Match"), etag)) {
            return new RuntimeResponse(304, common(correlationId, extra), Optional.empty(), new byte[0]);
        }
        return new RuntimeResponse(200, common(correlationId, extra), Optional.of(type), body);
    }

    private RuntimeResponse health(RuntimeRequest request, String correlationId) {
        if (!request.method().equals("GET")) {
            return new RuntimeResponse(405, common(correlationId, Map.of("Allow", "GET")), Optional.of(ProblemDetails.CONTENT_TYPE),
                    ProblemDetails.of(ProblemKind.METHOD_NOT_ALLOWED, "").withContext("", "", correlationId).toJson());
        }
        if (request.rawPath().equals("/health/ready") && !ready) {
            return new RuntimeResponse(503, common(correlationId, Map.of()), Optional.of(ProblemDetails.CONTENT_TYPE),
                    ProblemDetails.of(ProblemKind.UNAVAILABLE, "").withContext("", "", correlationId).toJson());
        }
        return new RuntimeResponse(200, common(correlationId, Map.of()), Optional.of(HttpBinding.JSON), HEALTH_BODY);
    }

    private RuntimeResponse notAllowed(Set<HttpMethod> allowed, Trace trace, String correlationId) {
        String allow = allowed.stream().map(Enum::name).sorted().collect(Collectors.joining(", "));
        return problem(ProblemDetails.of(ProblemKind.METHOD_NOT_ALLOWED, ""), trace, correlationId, Map.of("Allow", allow));
    }

    /** The methods of the routes that match a path, for a method that the gateway does not serve. */
    private static Set<HttpMethod> served(TenantRuntime tenant, String rest) {
        Set<HttpMethod> found = EnumSet.noneOf(HttpMethod.class);
        for (HttpMethod candidate : HttpMethod.values()) {
            if (tenant.routes().match(candidate, rest) instanceof RouteMatch.Found) {
                found.add(candidate);
            }
        }
        return found;
    }

    private RuntimeResponse invalid(List<ValueProblem> problems, Trace trace, String correlationId) {
        problems.forEach(p -> trace.problems.add(p.code()));
        return problem(ProblemDetails.forRequestProblems(problems), trace, correlationId, Map.of());
    }

    private RuntimeResponse kind(ProblemKind kind, Trace trace, String correlationId) {
        return problem(ProblemDetails.of(kind, ""), trace, correlationId, Map.of());
    }

    private RuntimeResponse problem(ProblemDetails details, Trace trace, String correlationId, Map<String, String> extra) {
        if (trace.problems.isEmpty()) {
            String type = details.type();
            trace.problems.add(type.substring(type.lastIndexOf('/') + 1));
        }
        ProblemDetails withContext = details.withContext(trace.tenant == null ? "" : trace.tenant,
                trace.environment == null ? "" : trace.environment, correlationId);
        return new RuntimeResponse(details.status(), common(correlationId, extra), Optional.of(ProblemDetails.CONTENT_TYPE), withContext.toJson());
    }

    private static Map<String, String> common(String correlationId, Map<String, String> extra) {
        Map<String, String> headers = new LinkedHashMap<>(extra);
        headers.put("X-Content-Type-Options", "nosniff");
        headers.putIfAbsent("Cache-Control", "no-store");
        headers.put(CORRELATION_HEADER, correlationId);
        return headers;
    }

    private static Optional<HttpMethod> parse(String method) {
        for (HttpMethod candidate : HttpMethod.values()) {
            if (candidate.name().equals(method)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static String method(String method) {
        return parse(method).map(Enum::name).orElse("OTHER");
    }

    /** The id of the request: the one the caller sent if it has the right form, otherwise a new one. */
    public static String correlationId(Map<String, List<String>> headers) {
        Set<String> candidates = new TreeSet<>();
        headers.forEach((name, values) -> {
            if (name.equalsIgnoreCase(CORRELATION_HEADER)) {
                candidates.addAll(values);
            }
        });
        if (candidates.size() == 1) {
            String value = candidates.iterator().next();
            if (CORRELATION.matcher(value).matches()) {
                return value;
            }
        }
        return UUID.randomUUID().toString();
    }
}
