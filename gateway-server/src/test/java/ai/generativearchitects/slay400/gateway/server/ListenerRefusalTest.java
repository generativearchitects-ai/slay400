package ai.generativearchitects.slay400.gateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.server.ServerFixture.Raw;
import io.helidon.http.DirectHandler;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the listener refuses before the pipeline sees a request (kickoff 11, A3): 413, 414 and 431, each with the gateway's
 * problem body and a type of its own (slay400-core 0.1.0-alpha.3), a correlation id in the header, the body and the access line,
 * and the caller's own id only when its headers were read within the limits (413).
 */
class ListenerRefusalTest {

    private static final String ITEMS = "POST /acme/test/items/ABC12345/quantity?warehouse=W01 HTTP/1.1\r\nHost: x\r\nX-Channel: WEB\r\nContent-Type: application/json\r\n";
    private static final String TYPE = "\"type\":\"https://slay400.dev/problems/";

    @TempDir
    Path dir;

    @Test
    void headersOverTheLimitAre431WithTheirTypeAndAnIdTheGatewayMade() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw("GET /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nX-Correlation-Id: mine-431\r\nX-Big: " + "a".repeat(70000)
                    + "\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).isEqualTo(431);
            assertThat(raw.head()).startsWith("HTTP/1.1 431 Request Header Fields Too Large");
            assertThat(raw.headers()).containsEntry("content-type", "application/problem+json");
            assertThat(raw.body()).contains(TYPE + "headers-too-large\"").contains("\"status\":431").doesNotContain("mine-431").doesNotContain("aaaa");
            String id = raw.headers().get("x-correlation-id");
            assertThat(raw.body()).contains("\"correlationId\":\"" + id + "\"");
            assertThat(accessLine(server, id)).contains("\"status\":431").contains("\"problems\":[\"headers-too-large\"]").doesNotContain("\"tenant\"");
        }
    }

    @Test
    void aBodyOverTheLimitIs413WithItsTypeAndTheCallersOwnId() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw(ITEMS + "X-Correlation-Id: mine-413\r\nContent-Length: " + (ServerLimits.DEFAULTS.maxPayloadBytes() + 1)
                    + "\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).isEqualTo(413);
            assertThat(raw.body()).contains(TYPE + "body-too-large\"").contains("\"correlationId\":\"mine-413\"")
                    .contains("\"instance\":\"urn:slay400:request:mine-413\"");
            assertThat(raw.headers()).containsEntry("x-correlation-id", "mine-413");
            assertThat(accessLine(server, "mine-413")).contains("\"status\":413").contains("\"problems\":[\"body-too-large\"]");
        }
    }

    @Test
    void aBodyOverTheLimitWithAnIdOfTheWrongFormGetsOneTheGatewayMakes() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw(ITEMS + "X-Correlation-Id: not an id {}\r\nContent-Length: " + (ServerLimits.DEFAULTS.maxPayloadBytes() + 1)
                    + "\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).isEqualTo(413);
            assertThat(raw.headers().get("x-correlation-id")).matches("[0-9a-f-]{36}");
            assertThat(raw.body()).doesNotContain("not an id");
        }
    }

    @Test
    void aRequestLineOverTheLimitIs414WithItsTypeAndAnIdTheGatewayMade() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw("GET /acme/test/" + "a".repeat(9000) + " HTTP/1.1\r\nHost: x\r\nX-Correlation-Id: mine-414\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).isEqualTo(414);
            assertThat(raw.body()).contains(TYPE + "uri-too-long\"").doesNotContain("mine-414").doesNotContain("aaaa");
            String id = raw.headers().get("x-correlation-id");
            assertThat(accessLine(server, id)).contains("\"status\":414").contains("\"problems\":[\"uri-too-long\"]");
        }
    }

    @Test
    void aMalformedRequestLineIsStill400() throws Exception {
        try (ServerFixture server = new ServerFixture(dir)) {
            Raw raw = server.raw("NOT A REQUEST\r\n\r\n");
            assertThat(raw.status()).isEqualTo(400);
            assertThat(raw.body()).contains(TYPE + "request-invalid\"");
        }
    }

    @Test
    void onlyHelidonsMessageForHeadersOverTheLimitMakesA431() {
        // The message Helidon 4.5.7 throws from its header parser: a Helidon that words it otherwise fails here.
        assertThat(HelidonServer.HEADERS_TOO_LARGE).isEqualTo("Header size exceeded");
        assertThat(HelidonServer.status(DirectHandler.EventType.BAD_REQUEST, 400, "Header size exceeded")).isEqualTo(431);
        assertThat(HelidonServer.status(DirectHandler.EventType.BAD_REQUEST, 400, "Invalid header, missing colon")).isEqualTo(400);
        assertThat(HelidonServer.status(DirectHandler.EventType.BAD_REQUEST, 400, null)).isEqualTo(400);
        assertThat(HelidonServer.status(DirectHandler.EventType.OTHER, 400, "Header size exceeded")).isEqualTo(400);
        assertThat(HelidonServer.status(DirectHandler.EventType.PAYLOAD_TOO_LARGE, 413, null)).isEqualTo(413);
        assertThat(HelidonServer.status(DirectHandler.EventType.INTERNAL_ERROR, 200, null)).isEqualTo(500);
        assertThat(HelidonServer.httpStatus(431).reasonPhrase()).isEqualTo("Request Header Fields Too Large");
        assertThat(HelidonServer.httpStatus(414).code()).isEqualTo(414);
    }

    /** The access line of the request with this correlation id, waiting a little for it. */
    private static String accessLine(ServerFixture server, String correlationId) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            for (String line : server.log) {
                if (line.contains("\"correlationId\":\"" + correlationId + "\"")) {
                    return line;
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("no access line with " + correlationId + " in " + server.log);
    }
}
