package ai.generativearchitects.slay400.gateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.Fixtures;
import ai.generativearchitects.slay400.gateway.TestCertificates;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.gateway.load.Started;
import ai.generativearchitects.slay400.gateway.metrics.PrometheusText;
import ai.generativearchitects.slay400.gateway.server.ServerFixture.Raw;
import io.helidon.webserver.WebServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code /metrics} on the management listener (kickoff 08, Part C, and kickoff 11, Part B): 200 with
 * {@code text/plain; version=0.0.4} and the text, read back by {@link PrometheusText}; any method but GET is 405; served also
 * when the gateway is not ready; never on the API listener; the answers of the listener's refusals counted under empty labels.
 */
class MetricsEndpointTest {

    @TempDir
    Path dir;

    private static String get(String path) {
        return "GET " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n";
    }

    @Test
    void metricsAreServedOnTheManagementListenerInTheTextFormat() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            server.raw(get("/acme/test/orders/1001/status"));
            Raw raw = server.raw(server.management, "GET /metrics HTTP/1.1\r\nHost: x\r\nX-Correlation-Id: scrape-1\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).isEqualTo(200);
            assertThat(raw.headers()).containsEntry("content-type", "text/plain; version=0.0.4").containsEntry("x-correlation-id", "scrape-1")
                    .containsEntry("cache-control", "no-store");
            PrometheusText metrics = PrometheusText.parse(raw.body());
            assertThat(metrics.value("rpgapi_requests_total", "tenant", "acme", "environment", "test", "operation", "ordstatus", "status", "200"))
                    .isEqualTo(1.0);
            assertThat(metrics.value("rpgapi_bundle_info", "tenant", "acme", "name", "shop", "version", "1.0.0")).isEqualTo(1.0);
            assertThat(metrics.value("rpgapi_ready")).isEqualTo(1.0);
            assertThat(metrics.named("rpgapi_tls_certificate_expiry_seconds")).isEmpty();
            // The read has an access line, without tenant.
            assertThat(server.log).anyMatch(line -> line.contains("\"correlationId\":\"scrape-1\"") && line.contains("\"status\":200")
                    && !line.contains("\"tenant\""));
        }
    }

    @Test
    void healthChecksScrapesAndTheManagementListenerAreCountedNowhere() throws Exception {
        // Decision 157: the three metrics of requests count only requests of the API.
        try (ServerFixture server = new ServerFixture(dir)) {
            server.raw(get("/acme/test/orders/1001/status"));
            server.raw(get("/nobody/x"));
            String before = requestLines(server.raw(server.management, get("/metrics")).body());
            for (int i = 0; i < 5; i++) {
                assertThat(server.raw(get("/health/live")).status()).isEqualTo(200);
                assertThat(server.raw(get("/health/ready")).status()).isEqualTo(200);
                assertThat(server.raw(server.management, get("/health/live")).status()).isEqualTo(200);
                assertThat(server.raw(server.management, get("/health/ready")).status()).isEqualTo(200);
                assertThat(server.raw(server.management, get("/metrics")).status()).isEqualTo(200);
            }
            assertThat(server.raw(server.management, get("/nowhere")).status()).isEqualTo(404);
            assertThat(server.raw(server.management, "POST /metrics HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").status())
                    .isEqualTo(405);
            server.raw(server.management, "GET /metrics HTTP/1.1\r\nHost: x\r\nX-Big: " + "a".repeat(70000) + "\r\nConnection: close\r\n\r\n");
            String after = requestLines(server.raw(server.management, get("/metrics")).body());
            assertThat(after).isEqualTo(before);
            // Only the two requests of the API: the call and the unknown tenant.
            PrometheusText metrics = PrometheusText.parse(server.raw(server.management, get("/metrics")).body());
            assertThat(metrics.named("rpgapi_requests_total")).hasSize(2);
            assertThat(metrics.value("rpgapi_requests_total", "tenant", "", "status", "404")).isEqualTo(1.0);
            assertThat(metrics.value("rpgapi_requests_total", "tenant", "", "status", "200")).isNull();
            assertThat(metrics.value("rpgapi_request_duration_seconds_count", "tenant", "")).isEqualTo(1.0);
            // Every one of them still has its access line: 20 health checks and 7 scrapes so far, all 200 and without tenant.
            assertThat(server.log.stream().filter(line -> line.contains("\"status\":200") && !line.contains("\"tenant\""))).hasSizeGreaterThanOrEqualTo(27);
        }
    }

    /** The samples of the three metrics of requests, other than the in-flight gauge, which a scrape in progress does not touch. */
    private static String requestLines(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.startsWith("rpgapi_requests_total") || line.startsWith("rpgapi_request_duration_seconds") || line.startsWith("rpgapi_requests_in_flight")) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    @Test
    void anyMethodButGetIs405WithAllowGet() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            for (String method : new String[] {"POST", "PUT", "DELETE", "HEAD", "OPTIONS"}) {
                Raw raw = server.raw(server.management, method + " /metrics HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
                assertThat(raw.status()).as(method).isEqualTo(405);
                assertThat(raw.headers()).as(method).containsEntry("allow", "GET");
                if (!method.equals("HEAD")) {
                    assertThat(raw.body()).as(method).contains("\"type\":\"https://slay400.dev/problems/method-not-allowed\"");
                }
            }
        }
    }

    @Test
    void metricsAreServedAlsoWhenTheGatewayIsNotReady() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            server.started.gateway().ready(false);
            assertThat(server.raw(server.management, get("/health/ready")).status()).isEqualTo(503);
            Raw raw = server.raw(server.management, get("/metrics"));
            assertThat(raw.status()).isEqualTo(200);
            assertThat(PrometheusText.parse(raw.body()).value("rpgapi_ready")).isEqualTo(0.0);
        }
    }

    @Test
    void theApiListenerNeverServesMetrics() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw(get("/metrics"));
            assertThat(raw.status()).isEqualTo(404);
            assertThat(raw.body()).doesNotContain("rpgapi_");
        }
    }

    @Test
    void theRefusalsOfTheListenerAreCountedUnderEmptyLabelsWithTheirStatus() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            server.raw("GET /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nX-Big: " + "a".repeat(70000) + "\r\nConnection: close\r\n\r\n");
            server.raw("GET /acme/test/" + "a".repeat(9000) + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            server.raw("POST /acme/test/items/ABC12345/quantity HTTP/1.1\r\nHost: x\r\nContent-Length: " + (ServerLimits.DEFAULTS.maxPayloadBytes() + 1)
                    + "\r\nConnection: close\r\n\r\n");
            PrometheusText metrics = PrometheusText.parse(server.raw(server.management, get("/metrics")).body());
            for (String status : new String[] {"413", "414", "431"}) {
                assertThat(metrics.value("rpgapi_requests_total", "tenant", "", "environment", "", "operation", "", "status", status)).as(status).isEqualTo(1.0);
            }
        }
    }

    @Test
    void withTlsTheExpiryOfTheCertificateIsAGauge() throws Exception {
        TestCertificates.Pair pair = TestCertificates.rsa(dir, "tls", 365);
        int[] ports = ServerFixture.freePorts(2);
        String config = "server:\n  port: " + ports[0] + "\n  tls: { certificate: tls.crt, key: tls.key }\nmanagement:\n  port: " + ports[1] + "\n"
                + Fixtures.SHOP_CONFIG;
        assertThat(Files.exists(pair.certificateFile())).isTrue();
        StartResult result = Fixtures.start(dir, config, Map.of(), new ArrayList<>());
        Started started = result.started().orElseThrow(() -> new IllegalStateException(result.diagnostics().toString()));
        WebServer server = HelidonServer.start(started);
        try {
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            String body = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + ports[1] + "/metrics")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString()).body();
            assertThat(PrometheusText.parse(body).value("rpgapi_tls_certificate_expiry_seconds"))
                    .isEqualTo((double) pair.certificate().getNotAfter().toInstant().getEpochSecond());
        } finally {
            HelidonServer.stop(server, started.gateway());
            started.close();
        }
    }
}
