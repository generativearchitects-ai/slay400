package ai.generativearchitects.slay400.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.load.GatewayLoader;
import ai.generativearchitects.slay400.gateway.load.Started;
import ai.generativearchitects.slay400.gateway.pipeline.ApiDescriptions;
import ai.generativearchitects.slay400.gateway.pipeline.EnvironmentRuntime;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeRequest;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeResponse;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import ai.generativearchitects.slay400.gateway.pipeline.TenantRuntime;
import ai.generativearchitects.slay400.gateway.call.CallOutcome;
import ai.generativearchitects.slay400.gateway.metrics.Metrics;
import ai.generativearchitects.slay400.pcml.codec.WireValue;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/**
 * The descriptions of the APIs at {@code /{tenant}/{environment}/openapi} (kickoff 16, decision 175), with the invented {@code shop}
 * fixture: the listing for a program and for a person, the documents, the headers, the refusals, the switch, and what the metrics
 * and the logs say about them.
 */
class DescriptionsTest {

    @TempDir
    Path dir;

    private final List<String> access = new CopyOnWriteArrayList<>();
    private Started started;

    @AfterEach
    void close() {
        if (started != null) {
            started.close();
        }
    }

    private Started start(String config) {
        var result = GatewayLoader.load(Fixtures.write(dir, "gateway.yaml", config), name -> null, access::add);
        assertThat(result.started()).as(result.diagnostics().toString()).isPresent();
        started = result.started().get();
        return started;
    }

    private Started shop() {
        Fixtures.bundle(dir, "shop");
        return start(Fixtures.SHOP_CONFIG);
    }

    private RuntimeResponse send(String method, String path, String... headers) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (int i = 0; i < headers.length; i += 2) {
            map.computeIfAbsent(headers[i], k -> new ArrayList<>()).add(headers[i + 1]);
        }
        return started.gateway().handle(new RuntimeRequest(method, path, Map.of(), map, Optional.empty(), () -> new byte[0]));
    }

    private RuntimeResponse get(String path, String... headers) {
        return send("GET", path, headers);
    }

    private static String text(RuntimeResponse response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static Object yaml(String text) {
        return new Load(LoadSettings.builder().build()).loadFromString(text);
    }

    // ------------------------------------------------------------------ the listing

    @Test
    void theListingForAProgramSaysEveryApiAndOperationInAFixedOrder() {
        shop();
        RuntimeResponse response = get("/acme/test/openapi");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.contentType()).contains("application/json");
        assertThat(text(response)).isEqualTo("""
                {
                  "tenant": "acme",
                  "environment": "test",
                  "apis": [
                    {
                      "bundle": "shop",
                      "bundleVersion": "1.0.0",
                      "name": "itemqty",
                      "title": "itemqty",
                      "document": "/acme/test/openapi/shop/itemqty.yaml",
                      "operations": [
                        {"method": "POST", "path": "/acme/test/items/{sku}/quantity", "summary": "Sets the quantity of an item in a warehouse"}
                      ]
                    },
                    {
                      "bundle": "shop",
                      "bundleVersion": "1.0.0",
                      "name": "ordstatus",
                      "title": "ordstatus",
                      "document": "/acme/test/openapi/shop/ordstatus.yaml",
                      "operations": [
                        {"method": "GET", "path": "/acme/test/orders/{orderNumber}/status", "summary": "Returns the status of a purchase order"}
                      ]
                    }
                  ]
                }
                """);
        // The same answer for every environment, with its own paths.
        assertThat(text(get("/acme/prod/openapi"))).contains("\"environment\": \"prod\"", "/acme/prod/orders/{orderNumber}/status")
                .doesNotContain("/acme/test/");
    }

    @Test
    void theListingForAPersonIsPlainHtmlThatSaysTheSame() {
        shop();
        RuntimeResponse html = get("/acme/test/openapi", "Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        assertThat(html.status()).isEqualTo(200);
        assertThat(html.contentType()).contains("text/html; charset=utf-8");
        String page = text(html);
        assertThat(page).startsWith("<!doctype html>\n<html lang=\"en\">").endsWith("</html>\n");
        // Nothing to run, style or fetch: it works with no network and under any content policy.
        assertThat(page.toLowerCase()).doesNotContain("<script", "<style", "<link", "<img", "<iframe", "<object", "<embed", "<form", "<meta http-equiv",
                " src=", "http:", "https:", "javascript:", "onload=", "style=");
        // The same content as the JSON, read back from the page.
        Map<?, ?> json = (Map<?, ?>) yaml(text(get("/acme/test/openapi")));
        List<String> fromJson = new ArrayList<>();
        for (Object api : (List<?>) json.get("apis")) {
            Map<?, ?> entry = (Map<?, ?>) api;
            fromJson.add("api " + entry.get("title") + " " + entry.get("name") + " " + entry.get("bundle") + " " + entry.get("bundleVersion") + " " + entry.get("document"));
            for (Object operation : (List<?>) entry.get("operations")) {
                Map<?, ?> op = (Map<?, ?>) operation;
                fromJson.add("op " + op.get("method") + " " + op.get("path") + " " + op.get("summary"));
            }
        }
        List<String> fromHtml = new ArrayList<>();
        Matcher header = Pattern.compile("<h2>(.*?)</h2>\\n<p>API (.*?), bundle (.*?) (.*?)\\. <a href=\"(.*?)\">OpenAPI document</a></p>\\n<ul>\\n((?:<li>.*?</li>\\n)*)</ul>")
                .matcher(page);
        while (header.find()) {
            fromHtml.add("api " + header.group(1) + " " + header.group(2) + " " + header.group(3) + " " + header.group(4) + " " + header.group(5));
            Matcher item = Pattern.compile("<li><code>(\\S+) (\\S+)</code> (.*?)</li>").matcher(header.group(6));
            while (item.find()) {
                fromHtml.add("op " + item.group(1) + " " + item.group(2) + " " + item.group(3));
            }
        }
        assertThat(fromHtml).isNotEmpty().isEqualTo(fromJson);
    }

    @Test
    void everyTextOfABundleIsEscapedInTheHtmlAndInTheJson() {
        String hostile = "<script>alert(\"x\")</script> & 'q' </li>";
        var built = Fixtures.variant(dir, "hostile", "Returns the status of a purchase order", hostile);
        assertThat(built.hasError()).as(built.diagnostics().toString()).isFalse();
        start(Fixtures.SHOP_CONFIG.replace("./shop-1.0.0.rpgapi", "./hostile-1.0.0.rpgapi"));
        String page = text(get("/acme/test/openapi", "Accept", "text/html"));
        assertThat(page).doesNotContain("<script", "alert(\"x\")").contains("&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt; &amp; &#39;q&#39; &lt;/li&gt;");
        Map<?, ?> json = (Map<?, ?>) yaml(text(get("/acme/test/openapi")));
        Map<?, ?> ordstatus = (Map<?, ?>) ((List<?>) json.get("apis")).get(1);
        assertThat(((Map<?, ?>) ((List<?>) ordstatus.get("operations")).get(0)).get("summary")).isEqualTo(hostile);
    }

    @Test
    void whatTheRequestPrefersDecidesTheFormAndNoPreferenceIsJson() {
        shop();
        for (String json : new String[] {"", "*/*", "application/json", "application/*", "text/html;q=0.5, application/json", "text/plain", "application/json, text/html",
                "text/html;q=0, application/json", "text/html;q=abc", "text/*;q=0.2, application/json;q=0.3", "garbage"}) {
            RuntimeResponse response = json.isEmpty() ? get("/acme/test/openapi") : get("/acme/test/openapi", "Accept", json);
            assertThat(response.contentType().orElse("")).as("Accept: " + json).isEqualTo("application/json");
        }
        for (String html : new String[] {"text/html", "text/*", "text/html, application/json;q=0.9", "application/json;q=0.5, text/html", "text/html;q=0.8, */*;q=0.1",
                "TEXT/HTML"}) {
            assertThat(get("/acme/test/openapi", "Accept", html).contentType().orElse("")).as("Accept: " + html).startsWith("text/html");
        }
        // Several Accept headers are one list, and the name of a header is in any letter case.
        assertThat(get("/acme/test/openapi", "accept", "application/json;q=0.5", "ACCEPT", "text/html").contentType().orElse("")).startsWith("text/html");
        assertThat(ApiDescriptions.negotiate(List.of())).isEqualTo(ApiDescriptions.Form.JSON);
    }

    // ------------------------------------------------------------------ the documents

    private static String bundleDocument(Path bundle, String api) {
        try (ZipFile zip = new ZipFile(bundle.toFile()); InputStream in = zip.getInputStream(zip.getEntry("openapi/" + api + ".yaml"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lines of a document without its top-level {@code servers} block. */
    private static List<String> withoutServers(String document) {
        List<String> lines = new ArrayList<>(document.lines().toList());
        int start = lines.indexOf("servers:");
        int end = start + 1;
        while (end < lines.size() && (lines.get(end).startsWith(" ") || lines.get(end).startsWith("-"))) {
            end++;
        }
        lines.subList(start, end).clear();
        return lines;
    }

    @Test
    void aDocumentIsTheOneOfTheBundleWithOnlyItsServersChanged() {
        shop();
        for (String environment : new String[] {"test", "prod"}) {
            for (String api : new String[] {"ordstatus", "itemqty"}) {
                RuntimeResponse response = get("/acme/" + environment + "/openapi/shop/" + api + ".yaml");
                assertThat(response.status()).isEqualTo(200);
                assertThat(response.contentType()).contains("application/yaml");
                String original = bundleDocument(dir.resolve("shop-1.0.0.rpgapi"), api);
                // As parsed documents: the same, but for servers, which names the address it is served at.
                Map<Object, Object> expected = new LinkedHashMap<>((Map<?, ?>) yaml(original));
                expected.put("servers", List.of(Map.of("url", "/acme/" + environment)));
                assertThat(yaml(text(response))).isEqualTo(expected);
                // As text: not a line differs, outside the block of servers.
                assertThat(withoutServers(text(response))).isEqualTo(withoutServers(original));
                assertThat(text(response)).contains("servers:\n  - url: \"/acme/" + environment + "\"\npaths:");
            }
        }
        // What the core writes is two variables; nothing of them is left.
        assertThat(text(get("/acme/test/openapi/shop/ordstatus.yaml"))).doesNotContain("{tenant}", "{environment}", "variables:");
    }

    @Test
    void theHeadersOfEveryAnswerAreTheUsualOnesPlusTheEtagAndNoCacheAndNeverACorsHeader() {
        shop();
        for (String path : new String[] {"/acme/test/openapi", "/acme/test/openapi/shop/ordstatus.yaml"}) {
            RuntimeResponse response = get(path, "Origin", "https://elsewhere.example", "Access-Control-Request-Method", "GET");
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.headers()).containsEntry("Cache-Control", "no-cache").containsEntry("X-Content-Type-Options", "nosniff")
                    .containsKey("X-Correlation-Id").containsKey("ETag");
            assertThat(response.headers().get("ETag")).matches("\"[0-9a-f]{32}\"");
            assertThat(response.headers().keySet().stream().map(String::toLowerCase)).noneMatch(name -> name.startsWith("access-control-"));
        }
        assertThat(get("/acme/test/openapi").headers()).containsEntry("Vary", "Accept");
        assertThat(get("/acme/test/openapi/shop/ordstatus.yaml").headers()).doesNotContainKey("Vary");
        // The correlation id the client sent is the one answered, as for every other address.
        assertThat(get("/acme/test/openapi", "X-Correlation-Id", "mine-1").headers()).containsEntry("X-Correlation-Id", "mine-1");
    }

    @Test
    void theEtagIsTheSameForTheSameThingAndDiffersForAnotherOneAndAConditionalRequestGets304() {
        shop();
        String listing = get("/acme/test/openapi").headers().get("ETag");
        assertThat(get("/acme/test/openapi").headers().get("ETag")).isEqualTo(listing);
        // Another tenant's environment, another form, another document: another thing.
        assertThat(List.of(get("/acme/prod/openapi").headers().get("ETag"), get("/acme/test/openapi", "Accept", "text/html").headers().get("ETag"),
                get("/acme/test/openapi/shop/ordstatus.yaml").headers().get("ETag"), get("/acme/test/openapi/shop/itemqty.yaml").headers().get("ETag"),
                get("/acme/prod/openapi/shop/ordstatus.yaml").headers().get("ETag"), listing)).doesNotHaveDuplicates();
        for (String matching : new String[] {listing, "W/" + listing, "\"other\", " + listing, "*"}) {
            RuntimeResponse conditional = get("/acme/test/openapi", "If-None-Match", matching);
            assertThat(conditional.status()).as(matching).isEqualTo(304);
            assertThat(conditional.body()).isEmpty();
            assertThat(conditional.contentType()).isEmpty();
            assertThat(conditional.headers()).containsEntry("ETag", listing).containsEntry("Cache-Control", "no-cache");
        }
        assertThat(get("/acme/test/openapi", "If-None-Match", "\"other\"").status()).isEqualTo(200);
        assertThat(get("/acme/test/openapi", "if-none-match", listing).status()).isEqualTo(304);
        // The ETag of the other form is not the one of this form.
        assertThat(get("/acme/test/openapi", "Accept", "text/html", "If-None-Match", listing).status()).isEqualTo(200);
        // HEAD answers as GET does, the body apart (which the server leaves out).
        RuntimeResponse head = send("HEAD", "/acme/test/openapi");
        assertThat(head.status()).isEqualTo(200);
        assertThat(head.headers().get("ETag")).isEqualTo(listing);
        assertThat(send("HEAD", "/acme/test/openapi", "If-None-Match", listing).status()).isEqualTo(304);
    }

    // ------------------------------------------------------------------ what is not served

    @Test
    void anUnknownAddressIs404WhateverTheMethodAndAKnownOneWithAnotherMethodIs405() {
        shop();
        for (String path : new String[] {"/acme/test/openapi/", "/acme/test/openapi/shop", "/acme/test/openapi/shop/", "/acme/test/openapi/shop/ordstatus",
                "/acme/test/openapi/shop/ordstatus.yml", "/acme/test/openapi/shop/ordstatus.yaml/", "/acme/test/openapi/shop/ordstatus.yaml/x",
                "/acme/test/openapi/nobody/ordstatus.yaml", "/acme/test/openapi/shop/nobody.yaml", "/acme/test/openapi/shop/.yaml", "/acme/test/openapi//ordstatus.yaml",
                "/acme/test/openapi/SHOP/ordstatus.yaml", "/acme/test/openapi/shop/ORDSTATUS.yaml", "/acme/test/openapi/%zz/ordstatus.yaml", "/acme/test/openapi/shop/ordstatus%",
                "/acme/test/openapi/shop%2Fordstatus.yaml", "/acme/test/openapi/%ff/ordstatus.yaml", "/acme/test/openapi/x/y/z.yaml"}) {
            for (String method : new String[] {"GET", "HEAD", "POST", "DELETE"}) {
                RuntimeResponse response = send(method, path);
                assertThat(response.status()).as(method + " " + path).isEqualTo(404);
                assertThat(text(response)).as(path).contains("\"type\":\"https://slay400.dev/problems/not-found\"");
            }
        }
        for (String path : new String[] {"/acme/test/openapi", "/acme/test/openapi/shop/ordstatus.yaml"}) {
            for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "PROPFIND"}) {
                RuntimeResponse response = send(method, path);
                assertThat(response.status()).as(method + " " + path).isEqualTo(405);
                assertThat(response.headers()).containsEntry("Allow", "GET, HEAD");
                assertThat(text(response)).contains("\"type\":\"https://slay400.dev/problems/method-not-allowed\"");
            }
        }
        // An unknown tenant or environment is the 404 it is for every address; the first segment alone does not make the address ours.
        assertThat(get("/nobody/test/openapi").status()).isEqualTo(404);
        assertThat(get("/acme/nobody/openapi").status()).isEqualTo(404);
        assertThat(get("/acme/test").status()).isEqualTo(404);
    }

    @Test
    void thePercentEscapesOfTheFirstSegmentAreDecodedLikeTheRouteTableDecodesThem() {
        shop();
        assertThat(get("/acme/test/%6Fpenapi").status()).isEqualTo(200);
        assertThat(get("/acme/test/%6fpenapi/shop/ordstatus.yaml").status()).isEqualTo(200);
        assertThat(get("/acme/test/openap%69/shop/ord%73tatus.yaml").status()).isEqualTo(200);
        assertThat(get("/acme/test/%4Fpenapi").status()).isEqualTo(404);
    }

    @Test
    void withTheSwitchOffTheAddressesAre404LikeAnyOtherAndTheAddressStaysTheGatewaysOwn() {
        Fixtures.bundle(dir, "shop");
        start("server:\n  openapi:\n    enabled: false\n" + Fixtures.SHOP_CONFIG);
        for (String path : new String[] {"/acme/test/openapi", "/acme/test/openapi/shop/ordstatus.yaml", "/acme/test/%6Fpenapi"}) {
            RuntimeResponse response = get(path);
            assertThat(response.status()).as(path).isEqualTo(404);
            assertThat(text(response)).contains("\"type\":\"https://slay400.dev/problems/not-found\"");
            assertThat(response.headers()).doesNotContainKey("ETag");
        }
        // The operations do not change, and are counted as before.
        assertThat(get("/acme/test/orders/1001/status").status()).isEqualTo(200);
        String metrics = metrics();
        assertThat(metrics).contains("rpgapi_requests_total{tenant=\"acme\",environment=\"test\",operation=\"\",status=\"404\"} 3");
    }

    @Test
    void aRouteWithAPlaceholderAsFirstSegmentNeverGetsTheReservedAddress() {
        var built = Fixtures.variant(dir, "placeholder", "route: /items/{sku}/quantity", "route: /{sku}/quantity");
        assertThat(built.hasError()).as(built.diagnostics().toString()).isFalse();
        start(Fixtures.SHOP_CONFIG.replace("./shop-1.0.0.rpgapi", "./placeholder-1.0.0.rpgapi"));
        String body = "{\"quantity\":1}";
        RuntimeRequest other = new RuntimeRequest("POST", "/acme/test/abc/quantity", Map.of("warehouse", List.of("W01")), Map.of("X-Channel", List.of("WEB")),
                Optional.of("application/json"), () -> body.getBytes(StandardCharsets.UTF_8));
        // The operation answers for any other value of the placeholder ...
        assertThat(started.gateway().handle(other).status()).isEqualTo(200);
        // ... and not for the reserved word: that address is the gateway's, and there is nothing at it.
        RuntimeRequest reserved = new RuntimeRequest("POST", "/acme/test/openapi/quantity", Map.of("warehouse", List.of("W01")), Map.of("X-Channel", List.of("WEB")),
                Optional.of("application/json"), () -> body.getBytes(StandardCharsets.UTF_8));
        RuntimeResponse response = started.gateway().handle(reserved);
        assertThat(response.status()).isEqualTo(404);
        assertThat(text(response)).contains("not-found");
        assertThat(get("/acme/test/openapi").status()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ no backend, metrics, logs

    /** Calls through to the real caller and counts them. */
    private static final class CountingCaller implements ai.generativearchitects.slay400.gateway.call.ProgramCaller {
        final AtomicInteger calls = new AtomicInteger();
        private final ai.generativearchitects.slay400.gateway.call.ProgramCaller real;

        CountingCaller(ai.generativearchitects.slay400.gateway.call.ProgramCaller real) {
            this.real = real;
        }

        @Override
        public CallOutcome call(ai.generativearchitects.slay400.gateway.call.CallContext context, ai.generativearchitects.slay400.pcml.api.ApiOperation operation,
                                List<WireValue> input) {
            calls.incrementAndGet();
            return real.call(context, operation, input);
        }
    }

    @Test
    void noCallIsMadeToAnyBackendForAnyOfTheseAddresses() {
        shop();
        ServedSet set = started.gateway().served();
        List<CountingCaller> callers = new ArrayList<>();
        Map<String, TenantRuntime> tenants = new LinkedHashMap<>();
        set.tenants().forEach((name, tenant) -> {
            Map<String, EnvironmentRuntime> environments = new LinkedHashMap<>();
            tenant.environments().forEach((environment, runtime) -> {
                CountingCaller caller = new CountingCaller(runtime.caller());
                callers.add(caller);
                environments.put(environment, new EnvironmentRuntime(runtime.name(), runtime.backend(), caller, runtime.injected()));
            });
            tenants.put(name, new TenantRuntime(tenant.name(), tenant.routes(), tenant.operations(), environments, tenant.descriptions()));
        });
        started.gateway().serve(new ServedSet(tenants, set.bundles()));

        for (String path : new String[] {"/acme/test/openapi", "/acme/prod/openapi", "/acme/test/openapi/shop/ordstatus.yaml", "/acme/test/openapi/shop/nobody.yaml"}) {
            get(path);
            get(path, "Accept", "text/html");
            send("POST", path);
        }
        assertThat(callers).allSatisfy(caller -> assertThat(caller.calls).hasValue(0));
        // The control: an operation does call.
        assertThat(get("/acme/test/orders/1001/status").status()).isEqualTo(200);
        assertThat(callers.stream().mapToInt(c -> c.calls.get()).sum()).isEqualTo(1);
    }

    private String metrics() {
        return started.gateway().metrics().render(new Metrics.Snapshot(started.gateway().served(), started.gateway().ready(), List.of(), Optional.empty()));
    }

    @Test
    void theseRequestsAreLoggedWithTenantAndEnvironmentAndNoOperationAndCountedInNoMetricOfTheOperations() {
        shop();
        String before = metrics();
        assertThat(before).doesNotContain("rpgapi_requests_total{");
        get("/acme/test/openapi");
        get("/acme/test/openapi", "Accept", "text/html");
        get("/acme/test/openapi/shop/ordstatus.yaml");
        get("/acme/test/openapi/shop/nobody.yaml");
        send("POST", "/acme/test/openapi");
        send("HEAD", "/acme/prod/openapi");
        String etag = get("/acme/test/openapi").headers().get("ETag");
        get("/acme/test/openapi", "If-None-Match", etag);
        // Not counted: not one series of requests, of their duration, and nothing in flight.
        String after = metrics();
        assertThat(after).doesNotContain("rpgapi_requests_total{").doesNotContain("rpgapi_request_duration_seconds_count{");
        assertThat(after).contains("rpgapi_requests_in_flight 0");
        // Each has its access line: tenant and environment, the method and status, no operation, no route, no bundle.
        List<String> lines = access.stream().filter(l -> l.contains("\"status\"")).toList();
        assertThat(lines).hasSize(8);
        assertThat(lines).allSatisfy(line -> {
            assertThat(line).contains("\"tenant\":\"acme\"", "\"environment\":\"").contains("\"correlationId\":\"");
            assertThat(line).doesNotContain("\"operation\"", "\"route\"", "\"bundle\"");
        });
        assertThat(lines.get(3)).contains("\"status\":404", "\"problems\":[\"not-found\"]");
        assertThat(lines.get(4)).contains("\"method\":\"POST\"", "\"status\":405", "\"problems\":[\"method-not-allowed\"]");
        assertThat(lines.get(7)).contains("\"status\":304");
        // The control: an operation is counted, and an address that matched nothing is counted as before.
        get("/acme/test/orders/1001/status");
        get("/nobody/test/openapi");
        assertThat(metrics()).contains("rpgapi_requests_total{tenant=\"acme\",environment=\"test\",operation=\"ordstatus\",status=\"200\"} 1")
                .contains("rpgapi_requests_total{tenant=\"\",environment=\"\",operation=\"\",status=\"404\"} 1");
    }
}
