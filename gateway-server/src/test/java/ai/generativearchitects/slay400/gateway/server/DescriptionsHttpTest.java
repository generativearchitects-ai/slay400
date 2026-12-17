package ai.generativearchitects.slay400.gateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.server.ServerFixture.Raw;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The descriptions of the APIs over a real socket (kickoff 16, decision 175): the headers as a client sees them, HEAD, the 304,
 * the preflight that gets no permission, and the management listener, which serves none of it.
 */
class DescriptionsHttpTest {

    @TempDir
    static Path dir;
    static ServerFixture server;

    @BeforeAll
    static void start() {
        server = new ServerFixture(dir);
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    private static Raw request(String method, String path, String... headers) {
        StringBuilder text = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n");
        for (int i = 0; i < headers.length; i += 2) {
            text.append(headers[i]).append(": ").append(headers[i + 1]).append("\r\n");
        }
        return server.raw(text.append("\r\n").toString());
    }

    private static void noCors(Raw raw) {
        assertThat(raw.headers().keySet()).noneMatch(name -> name.startsWith("access-control-"));
    }

    @Test
    void theListingForAProgramIsJsonWithTheEtagAndNoPermissionForAnotherOrigin() {
        Raw raw = request("GET", "/acme/test/openapi", "Origin", "https://elsewhere.example", "Accept", "*/*");
        assertThat(raw.status()).isEqualTo(200);
        assertThat(raw.headers()).containsEntry("content-type", "application/json").containsEntry("cache-control", "no-cache")
                .containsEntry("vary", "Accept").containsEntry("x-content-type-options", "nosniff").containsKey("etag").containsKey("x-correlation-id");
        noCors(raw);
        assertThat(raw.body()).contains("\"tenant\": \"acme\"", "\"document\": \"/acme/test/openapi/shop/ordstatus.yaml\"");
    }

    @Test
    void aBrowserGetsThePlainPage() {
        Raw raw = request("GET", "/acme/test/openapi", "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8", "Origin", "https://elsewhere.example");
        assertThat(raw.status()).isEqualTo(200);
        assertThat(raw.headers().get("content-type")).isEqualTo("text/html; charset=utf-8");
        assertThat(raw.body()).startsWith("<!doctype html>").contains("<a href=\"/acme/test/openapi/shop/itemqty.yaml\">OpenAPI document</a>").doesNotContain("<script");
        noCors(raw);
    }

    @Test
    void everyDocumentTheListingLinksToIsServedWithItsServers() {
        Matcher links = Pattern.compile("\"document\": \"(.*?)\"").matcher(request("GET", "/acme/prod/openapi").body());
        int found = 0;
        while (links.find()) {
            found++;
            Raw document = request("GET", links.group(1));
            assertThat(document.status()).as(links.group(1)).isEqualTo(200);
            assertThat(document.headers().get("content-type")).isEqualTo("application/yaml");
            assertThat(document.body()).startsWith("openapi: \"3.1.0\"").contains("servers:\n  - url: \"/acme/prod\"\npaths:");
            noCors(document);
        }
        assertThat(found).isEqualTo(2);
    }

    @Test
    void aConditionalRequestIsAnswered304WithoutABody() {
        String etag = request("GET", "/acme/test/openapi").headers().get("etag");
        Raw raw = request("GET", "/acme/test/openapi", "If-None-Match", etag);
        assertThat(raw.status()).isEqualTo(304);
        assertThat(raw.body()).isEmpty();
        assertThat(raw.headers()).containsEntry("etag", etag).containsEntry("cache-control", "no-cache");
        noCors(raw);
        assertThat(request("GET", "/acme/test/openapi", "If-None-Match", "\"other\"").status()).isEqualTo(200);
    }

    @Test
    void headAnswersAsGetDoesAndSendsNoBody() {
        Raw get = request("GET", "/acme/test/openapi/shop/ordstatus.yaml");
        Raw head = request("HEAD", "/acme/test/openapi/shop/ordstatus.yaml");
        assertThat(head.status()).isEqualTo(200);
        assertThat(head.body()).isEmpty();
        assertThat(head.headers().get("etag")).isEqualTo(get.headers().get("etag"));
        assertThat(head.headers().get("content-type")).isEqualTo("application/yaml");
        // The length of the body that GET would send.
        assertThat(head.headers().get("content-length")).isEqualTo(get.headers().get("content-length"));
        assertThat(request("HEAD", "/acme/test/openapi").status()).isEqualTo(200);
        assertThat(request("HEAD", "/acme/test/openapi/shop/nobody.yaml").status()).isEqualTo(404);
    }

    @Test
    void aPreflightGetsNoPermissionAndOtherMethodsAre405WithAllow() {
        Raw preflight = request("OPTIONS", "/acme/test/openapi", "Origin", "https://elsewhere.example", "Access-Control-Request-Method", "GET",
                "Access-Control-Request-Headers", "x-token");
        assertThat(preflight.status()).isEqualTo(405);
        assertThat(preflight.headers()).containsEntry("allow", "GET, HEAD");
        assertThat(preflight.headers().get("content-type")).startsWith("application/problem+json");
        noCors(preflight);
        for (String method : new String[] {"POST", "PUT", "DELETE", "PATCH"}) {
            Raw raw = request(method, "/acme/test/openapi/shop/ordstatus.yaml", "Origin", "https://elsewhere.example");
            assertThat(raw.status()).as(method).isEqualTo(405);
            assertThat(raw.headers()).containsEntry("allow", "GET, HEAD");
            noCors(raw);
        }
    }

    @Test
    void theManagementListenerServesNoneOfIt() {
        for (String path : new String[] {"/acme/test/openapi", "/acme/test/openapi/shop/ordstatus.yaml", "/openapi"}) {
            Raw raw = server.raw(server.management, "GET " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            assertThat(raw.status()).as(path).isEqualTo(404);
            assertThat(raw.headers().get("content-type")).startsWith("application/problem+json");
        }
    }

    @Test
    void thePathAsSentIsMatchedNotItsQueryAndThePercentEscapesAreDecoded() {
        assertThat(request("GET", "/acme/test/openapi?x=1&y=2").status()).isEqualTo(200);
        assertThat(request("GET", "/acme/test/%6Fpenapi/shop/ordstatus.yaml").status()).isEqualTo(200);
        assertThat(request("GET", "/acme/test/openapi/shop/ordstatus.yaml?download=1").status()).isEqualTo(200);
        assertThat(request("GET", "/acme/test/openapi/shop/ordstatus.yaml/").status()).isEqualTo(404);
    }

    @Test
    void theseRequestsAreNotInTheMetricsOfTheOperations() {
        request("GET", "/acme/test/openapi");
        request("GET", "/acme/test/openapi/shop/ordstatus.yaml");
        request("GET", "/acme/test/openapi/shop/nobody.yaml");
        request("POST", "/acme/test/openapi");
        Raw metrics = server.raw(server.management, "GET /metrics HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertThat(metrics.status()).isEqualTo(200);
        assertThat(metrics.body()).doesNotContain("operation=\"\",status=\"404\"").doesNotContain("status=\"405\"");
        assertThat(metrics.body().lines().filter(line -> line.startsWith("rpgapi_requests_total{") && line.contains("tenant=\"acme\"")
                && line.contains("operation=\"\"")).toList()).isEmpty();
    }
}
