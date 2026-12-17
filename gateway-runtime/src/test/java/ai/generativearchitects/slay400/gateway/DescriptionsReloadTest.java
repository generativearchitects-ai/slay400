package ai.generativearchitects.slay400.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.load.GatewayLoader;
import ai.generativearchitects.slay400.gateway.load.StartOptions;
import ai.generativearchitects.slay400.gateway.load.Started;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeRequest;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeResponse;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import ai.generativearchitects.slay400.gateway.pipeline.TenantRuntime;
import ai.generativearchitects.slay400.tasks.BundleRequest;
import ai.generativearchitects.slay400.tasks.TaskResult;
import ai.generativearchitects.slay400.tasks.Tasks;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The descriptions follow the bundles that are served (kickoff 16): after a reload the listing, the documents and the routes say
 * the same thing, because they come from one snapshot; a refused reload changes none of them.
 */
class DescriptionsReloadTest {

    @TempDir
    Path dir;

    private long tick = Instant.parse("2026-12-01T00:00:00Z").getEpochSecond();
    private Started started;

    @AfterEach
    void close() {
        if (started != null) {
            started.close();
        }
    }

    /** A bundle from a copy of the {@code shop} repository without the APIs in {@code removed}, with texts replaced (file, old, new). */
    private Path build(String name, String version, List<String> removed, String... edits) {
        try {
            Path source = Files.createTempDirectory(dir, "src-" + name + "-");
            Path shop = Fixtures.root().resolve("shop");
            try (var files = Files.walk(shop)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    String relative = shop.relativize(file).toString();
                    if (relative.startsWith("target")) {
                        continue;
                    }
                    Path target = source.resolve(relative);
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(file, target);
                    }
                }
            }
            for (String api : removed) {
                try (var files = Files.walk(source.resolve("apis/" + api))) {
                    files.sorted(Collections.reverseOrder()).forEach(path -> path.toFile().delete());
                }
            }
            for (int i = 0; i < edits.length; i += 3) {
                Path file = source.resolve(edits[i]);
                String text = Files.readString(file);
                assertThat(text).contains(edits[i + 1]);
                Files.writeString(file, text.replace(edits[i + 1], edits[i + 2]));
            }
            Path target = Files.createTempDirectory(dir, "built-").resolve(name + "-" + version + ".rpgapi");
            TaskResult result = new Tasks(dir).bundle(source, new BundleRequest(name, version, target, Optional.empty(), Optional.empty()));
            assertThat(result.hasError()).as(result.diagnostics().toString()).isFalse();
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path orders(String version, String summary) {
        return build("orders", version, List.of("ITEMQTY"), "apis/ORDSTATUS/api.yaml", "Returns the status of a purchase order", summary);
    }

    private Path items(String version) {
        return build("items", version, List.of("ORDSTATUS"));
    }

    private void place(Path bundle, String name) {
        try {
            Path target = dir.resolve("bundles").resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(bundle, target, StandardCopyOption.REPLACE_EXISTING);
            Files.setLastModifiedTime(target, FileTime.from(Instant.ofEpochSecond(++tick)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void remove(String name) {
        try {
            Files.delete(dir.resolve("bundles").resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void start() {
        Path config = Fixtures.write(dir, "gateway.yaml", "reload:\n  intervalSeconds: 0\ntenants:\n  acme:\n    bundles: [./bundles]\n    environments:\n      test: { code: T0001, backend: mock }\n");
        var result = GatewayLoader.load(config, name -> null, line -> { }, StartOptions.mockOnly());
        assertThat(result.started()).as(result.diagnostics().toString()).isPresent();
        started = result.started().get();
    }

    private void settle() {
        started.reloader().poll();
        started.reloader().poll();
    }

    private RuntimeResponse get(String path, String... headers) {
        Map<String, List<String>> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < headers.length; i += 2) {
            map.put(headers[i], List.of(headers[i + 1]));
        }
        return started.gateway().handle(new RuntimeRequest("GET", path, Map.of(), map, Optional.empty(), () -> new byte[0]));
    }

    private int post(String path) {
        return started.gateway().handle(new RuntimeRequest("POST", path, Map.of(), Map.of(), Optional.of("application/json"),
                () -> "{\"quantity\":1}".getBytes(StandardCharsets.UTF_8))).status();
    }

    private String listing() {
        return new String(get("/acme/test/openapi").body(), StandardCharsets.UTF_8);
    }

    /** The method and route of every operation the listing names, and of every operation the routes serve: they are the same set. */
    private void listingAndRoutesAgree() {
        ServedSet set = started.gateway().served();
        TenantRuntime tenant = set.tenants().get("acme");
        TreeSet<String> served = new TreeSet<>();
        tenant.operations().keySet().forEach(operation -> served.add(operation.method() + " /acme/test" + operation.route()));
        TreeSet<String> listed = new TreeSet<>();
        var listing = ai.generativearchitects.slay400.gateway.pipeline.ApiDescriptions.listing("acme", "test", tenant.descriptions().orElseThrow());
        listing.apis().forEach(api -> api.operations().forEach(operation -> listed.add(operation.method() + " " + operation.path())));
        assertThat(listed).isEqualTo(served);
        // And the documents: one for each API of the listing, none for another.
        listing.apis().forEach(api -> assertThat(get(api.document().orElseThrow()).status()).isEqualTo(200));
    }

    @Test
    void aBundleAddedChangesTheListingTheDocumentsAndTheRoutesTogether() {
        place(orders("1.0.0", "Returns the status of a purchase order"), "a-orders.rpgapi");
        start();
        assertThat(listing()).contains("\"name\": \"ordstatus\"").doesNotContain("itemqty");
        assertThat(get("/acme/test/openapi/items/itemqty.yaml").status()).isEqualTo(404);
        assertThat(post("/acme/test/items/A1/quantity")).isEqualTo(404);
        listingAndRoutesAgree();

        place(items("1.0.0"), "b-items.rpgapi");
        settle();
        assertThat(listing()).contains("\"bundle\": \"orders\"", "\"bundle\": \"items\"", "\"name\": \"itemqty\"");
        assertThat(get("/acme/test/openapi/items/itemqty.yaml").status()).isEqualTo(200);
        assertThat(post("/acme/test/items/A1/quantity")).isEqualTo(200);
        listingAndRoutesAgree();
    }

    @Test
    void aBundleReplacedByANewVersionChangesTheVersionTheTextsAndTheEtags() {
        place(orders("1.0.0", "Returns the status of a purchase order"), "a-orders.rpgapi");
        start();
        String listingTag = get("/acme/test/openapi").headers().get("ETag");
        String documentTag = get("/acme/test/openapi/orders/ordstatus.yaml").headers().get("ETag");
        assertThat(listing()).contains("\"bundleVersion\": \"1.0.0\"", "Returns the status of a purchase order");

        place(orders("2.0.0", "Says where an order is"), "a-orders.rpgapi");
        settle();
        assertThat(listing()).contains("\"bundleVersion\": \"2.0.0\"", "Says where an order is").doesNotContain("1.0.0", "Returns the status");
        assertThat(new String(get("/acme/test/openapi/orders/ordstatus.yaml").body(), StandardCharsets.UTF_8)).contains("Says where an order is");
        assertThat(get("/acme/test/openapi").headers().get("ETag")).isNotEqualTo(listingTag);
        assertThat(get("/acme/test/openapi/orders/ordstatus.yaml").headers().get("ETag")).isNotEqualTo(documentTag);
        // A client that kept the old tag gets the new answer, not a 304.
        assertThat(get("/acme/test/openapi", "If-None-Match", listingTag).status()).isEqualTo(200);
        listingAndRoutesAgree();
    }

    @Test
    void aBundleRemovedTakesItsDocumentAndItsOperationsOffTheListing() {
        place(orders("1.0.0", "Returns the status of a purchase order"), "a-orders.rpgapi");
        place(items("1.0.0"), "b-items.rpgapi");
        start();
        assertThat(get("/acme/test/openapi/items/itemqty.yaml").status()).isEqualTo(200);
        remove("b-items.rpgapi");
        settle();
        assertThat(listing()).doesNotContain("itemqty", "items");
        assertThat(get("/acme/test/openapi/items/itemqty.yaml").status()).isEqualTo(404);
        assertThat(post("/acme/test/items/A1/quantity")).isEqualTo(404);
        listingAndRoutesAgree();
    }

    @Test
    void aRefusedReloadChangesNeitherTheListingNorTheDocumentsNorTheEtags() {
        place(orders("1.0.0", "Returns the status of a purchase order"), "a-orders.rpgapi");
        start();
        String listing = listing();
        String listingTag = get("/acme/test/openapi").headers().get("ETag");
        String document = new String(get("/acme/test/openapi/orders/ordstatus.yaml").body(), StandardCharsets.UTF_8);
        String documentTag = get("/acme/test/openapi/orders/ordstatus.yaml").headers().get("ETag");

        // A second bundle with a route in common is a conflict; one with a reserved route is refused for that.
        place(build("copy", "1.0.0", List.of("ITEMQTY")), "b-copy.rpgapi");
        settle();
        assertThat(listing()).isEqualTo(listing);
        place(build("reserved", "1.0.0", List.of("ORDSTATUS"), "apis/ITEMQTY/api.yaml", "route: /items/{sku}/quantity", "route: /openapi/items/{sku}/quantity"), "b-copy.rpgapi");
        settle();
        assertThat(listing()).isEqualTo(listing);
        assertThat(get("/acme/test/openapi").headers().get("ETag")).isEqualTo(listingTag);
        assertThat(new String(get("/acme/test/openapi/orders/ordstatus.yaml").body(), StandardCharsets.UTF_8)).isEqualTo(document);
        assertThat(get("/acme/test/openapi/orders/ordstatus.yaml").headers().get("ETag")).isEqualTo(documentTag);
        assertThat(get("/acme/test/openapi/reserved/itemqty.yaml").status()).isEqualTo(404);
        assertThat(get("/acme/test/openapi", "If-None-Match", listingTag).status()).isEqualTo(304);
        listingAndRoutesAgree();
    }

    @Test
    void aFileTouchedWithoutAChangeOfContentIsNoChangeAtAll() {
        place(orders("1.0.0", "Returns the status of a purchase order"), "a-orders.rpgapi");
        start();
        String tag = get("/acme/test/openapi").headers().get("ETag");
        Path bundle = dir.resolve("bundles/a-orders.rpgapi");
        try {
            Files.setLastModifiedTime(bundle, FileTime.from(Instant.ofEpochSecond(++tick)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        settle();
        assertThat(get("/acme/test/openapi").headers().get("ETag")).isEqualTo(tag);
    }
}
