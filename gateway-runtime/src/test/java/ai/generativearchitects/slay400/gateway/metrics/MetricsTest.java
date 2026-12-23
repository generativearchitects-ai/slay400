package ai.generativearchitects.slay400.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.Fixtures;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.gateway.pipeline.Gateway;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeRequest;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The metrics of kickoff 08, Part C, and kickoff 11, Part B, on the pipeline with the {@code shop} mock: each metric after known
 * requests, read back with {@link PrometheusText}; hostile paths and unknown tenants add no series; after a reload, operations
 * no longer served stop being reported; concurrent requests give exact counts.
 */
class MetricsTest {

    private static final String REQUESTS = "rpgapi_requests_total";

    @TempDir
    Path dir;

    private Gateway gateway;

    @BeforeEach
    void start() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        gateway = result.started().orElseThrow().gateway();
        gateway.ready(true);
    }

    private static RuntimeRequest get(String path) {
        return new RuntimeRequest("GET", path, Map.of(), Map.of(), Optional.empty(), () -> new byte[0]);
    }

    private PrometheusText scrape() {
        return scrape(new Metrics.Snapshot(gateway.served(), gateway.ready(), List.of(), Optional.empty()));
    }

    private PrometheusText scrape(Metrics.Snapshot snapshot) {
        return PrometheusText.parse(gateway.metrics().render(snapshot));
    }

    private static Metrics.Snapshot empty() {
        return new Metrics.Snapshot(new ServedSet(Map.of(), List.of()), true, List.of(), Optional.empty());
    }

    @Test
    void eachMetricAfterKnownRequests() {
        gateway.handle(get("/acme/test/orders/1001/status"));
        gateway.handle(get("/acme/test/orders/1001/status"));
        gateway.handle(get("/acme/test/orders/4/status"));
        gateway.handle(get("/acme/test/orders/6/status"));
        gateway.handle(get("/acme/test/orders/7/status"));
        gateway.handle(get("/acme/test/nowhere"));
        gateway.handle(get("/unknown/test/orders/1001/status"));
        gateway.refused("GET", 431, "c-1", "headers-too-large");

        PrometheusText metrics = scrape();
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "environment", "test", "operation", "ordstatus", "status", "200")).isEqualTo(2.0);
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "operation", "ordstatus", "status", "422")).isEqualTo(1.0);
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "operation", "ordstatus", "status", "503")).isEqualTo(1.0);
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "operation", "ordstatus", "status", "504")).isEqualTo(1.0);
        // A route that is not matched: the tenant and environment are known, the operation is empty.
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "environment", "test", "operation", "", "status", "404")).isEqualTo(1.0);
        // An unknown tenant and a refusal of the listener: empty labels, with their status.
        assertThat(metrics.value(REQUESTS, "tenant", "", "environment", "", "operation", "", "status", "404")).isEqualTo(1.0);
        assertThat(metrics.value(REQUESTS, "tenant", "", "environment", "", "operation", "", "status", "431")).isEqualTo(1.0);

        assertThat(metrics.value("rpgapi_request_duration_seconds_count", "tenant", "acme", "operation", "ordstatus")).isEqualTo(5.0);
        assertThat(metrics.value("rpgapi_backend_calls_total", "backend", "mock", "outcome", "ok")).isEqualTo(2.0);
        assertThat(metrics.value("rpgapi_backend_calls_total", "backend", "mock", "outcome", "program_error")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_backend_calls_total", "backend", "mock", "outcome", "connection")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_backend_calls_total", "backend", "mock", "outcome", "timeout")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_backend_call_duration_seconds_count", "tenant", "acme", "environment", "test", "backend", "mock")).isEqualTo(5.0);
        assertThat(metrics.value("rpgapi_requests_in_flight")).isEqualTo(0.0);
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "switched")).isEqualTo(0.0);
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "refused")).isEqualTo(0.0);
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "failed")).isEqualTo(0.0);
        assertThat(metrics.value("rpgapi_bundle_info", "tenant", "acme", "name", "shop", "version", "1.0.0")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_ready")).isEqualTo(1.0);
        assertThat(metrics.named("rpgapi_tls_certificate_expiry_seconds")).isEmpty();
        assertThat(metrics.named("rpgapi_pool_connections")).isEmpty();
    }

    @Test
    void theGaugesOfThePoolsTheCertificateAndReadiness() {
        Metrics.PoolGauge pool = new Metrics.PoolGauge() {
            @Override
            public String tenant() {
                return "acme";
            }

            @Override
            public String environment() {
                return "prod";
            }

            @Override
            public int inUse() {
                return 2;
            }

            @Override
            public int idle() {
                return 1;
            }

            @Override
            public int max() {
                return 4;
            }
        };
        gateway.ready(false);
        Instant notAfter = Instant.parse("2027-12-01T00:00:00Z");
        PrometheusText metrics = scrape(new Metrics.Snapshot(gateway.served(), gateway.ready(), List.of(pool), Optional.of(notAfter)));
        assertThat(metrics.value("rpgapi_pool_connections", "tenant", "acme", "environment", "prod", "state", "in_use")).isEqualTo(2.0);
        assertThat(metrics.value("rpgapi_pool_connections", "state", "idle")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_pool_connections", "state", "max")).isEqualTo(4.0);
        assertThat(metrics.value("rpgapi_tls_certificate_expiry_seconds")).isEqualTo((double) notAfter.getEpochSecond());
        assertThat(metrics.value("rpgapi_ready")).isEqualTo(0.0);
    }

    @Test
    void hostilePathsAndUnknownTenantsAddNoSeries() {
        gateway.handle(get("/nobody/x/y"));
        gateway.handle(get("/acme/test/nothing"));
        int before = scrape().named(REQUESTS).size();
        List<String> hostile = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            hostile.add("/t" + i + "%22%7D%0A/e\"" + i + "/x");
            hostile.add("/acme/test/" + i + "\"},{evil=\"" + i);
            hostile.add("/acme/e" + i + "/orders/1001/status");
            hostile.add("/é中" + i + "/\n" + i + "/x");
        }
        hostile.forEach(path -> gateway.handle(get(path)));
        PrometheusText metrics = scrape();
        assertThat(metrics.named(REQUESTS)).hasSize(before);
        String text = gateway.metrics().render(new Metrics.Snapshot(gateway.served(), true, List.of(), Optional.empty()));
        assertThat(text).doesNotContain("evil").doesNotContain("t17").doesNotContain("e17").doesNotContain("中");
        assertThat(metrics.value(REQUESTS, "tenant", "", "environment", "", "operation", "", "status", "404")).isEqualTo(901.0);
        assertThat(metrics.value(REQUESTS, "tenant", "acme", "environment", "test", "operation", "", "status", "404")).isEqualTo(301.0);
    }

    @Test
    void afterAReloadOperationsNoLongerServedStopBeingReportedAndOthersKeepTheirValues() {
        gateway.handle(get("/acme/test/orders/1001/status"));
        gateway.handle(get("/nobody/x/y"));
        ServedSet shop = gateway.served();
        // A set without the shop's operations, as after a reload that removed its bundle.
        gateway.serve(new ServedSet(Map.of(), List.of()));
        PrometheusText without = scrape();
        assertThat(without.named(REQUESTS).stream().filter(s -> s.labels().get("operation").equals("ordstatus"))).isEmpty();
        assertThat(without.named("rpgapi_request_duration_seconds_count").stream().filter(s -> s.labels().get("operation").equals("ordstatus"))).isEmpty();
        assertThat(without.named("rpgapi_bundle_info")).isEmpty();
        assertThat(without.value(REQUESTS, "tenant", "", "status", "404")).isEqualTo(1.0);
        // Served again: the counter has kept its value.
        gateway.serve(shop);
        gateway.handle(get("/acme/test/orders/1001/status"));
        assertThat(scrape().value(REQUESTS, "operation", "ordstatus", "status", "200")).isEqualTo(2.0);
    }

    @Test
    void concurrentRequestsGiveExactCounts() throws Exception {
        int threads = 16;
        int each = 250;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> done = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int thread = t;
            done.add(pool.submit(() -> {
                go.await();
                for (int i = 0; i < each; i++) {
                    gateway.handle(get(thread % 2 == 0 ? "/acme/test/orders/1001/status" : "/acme/test/orders/4/status"));
                }
                return null;
            }));
        }
        go.countDown();
        for (Future<?> future : done) {
            future.get();
        }
        pool.shutdown();
        PrometheusText metrics = scrape();
        double half = threads / 2.0 * each;
        assertThat(metrics.value(REQUESTS, "operation", "ordstatus", "status", "200")).isEqualTo(half);
        assertThat(metrics.value(REQUESTS, "operation", "ordstatus", "status", "422")).isEqualTo(half);
        assertThat(metrics.value("rpgapi_request_duration_seconds_count", "operation", "ordstatus")).isEqualTo(2 * half);
        assertThat(metrics.value("rpgapi_backend_calls_total", "outcome", "ok")).isEqualTo(half);
        assertThat(metrics.value("rpgapi_backend_calls_total", "outcome", "program_error")).isEqualTo(half);
        assertThat(metrics.value("rpgapi_requests_in_flight")).isEqualTo(0.0);
    }

    @Test
    void aHistogramAgreesWithItselfInEveryReadTakenWhileItIsWritten() throws Exception {
        // _count is the +Inf bucket of the same pass, so they are equal in every read (review of PR #15, change 2); PrometheusText
        // refuses a read in which they differ.
        Metrics metrics = new Metrics();
        java.util.concurrent.atomic.AtomicBoolean writing = new java.util.concurrent.atomic.AtomicBoolean(true);
        List<Thread> writers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            writers.add(Thread.ofPlatform().start(() -> {
                long n = 0;
                while (writing.get()) {
                    metrics.request("", "", "", 404, (n++ % 100) * 1_000_000L);
                    metrics.call("a", "e", "mock", Metrics.CallOutcome.OK, (n % 100) * 1_000_000L);
                }
            }));
        }
        int reads = 0;
        try {
            long until = System.nanoTime() + 1_500_000_000L;
            while (System.nanoTime() < until || reads < 200) {
                PrometheusText read = PrometheusText.parse(metrics.render(empty()));
                assertThat(read.value("rpgapi_request_duration_seconds_count")).isEqualTo(read.value("rpgapi_request_duration_seconds_bucket", "le", "+Inf"));
                assertThat(read.value("rpgapi_backend_call_duration_seconds_count"))
                        .isEqualTo(read.value("rpgapi_backend_call_duration_seconds_bucket", "le", "+Inf"));
                reads++;
            }
        } finally {
            writing.set(false);
            for (Thread writer : writers) {
                writer.join();
            }
        }
        assertThat(reads).isGreaterThanOrEqualTo(200);
    }

    @Test
    void reloadOutcomesAreCounted() {
        gateway.metrics().reload(Metrics.ReloadOutcome.SWITCHED);
        gateway.metrics().reload(Metrics.ReloadOutcome.REFUSED);
        gateway.metrics().reload(Metrics.ReloadOutcome.REFUSED);
        PrometheusText metrics = scrape();
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "switched")).isEqualTo(1.0);
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "refused")).isEqualTo(2.0);
        assertThat(metrics.value("rpgapi_reloads_total", "outcome", "failed")).isEqualTo(0.0);
    }

    @Test
    void aDurationFallsInItsBucketAndTheBucketsAreCumulative() {
        Metrics metrics = new Metrics();
        metrics.request("a", "b", "", 404, 3_000_000L);
        metrics.request("a", "b", "", 404, 70_000_000L);
        metrics.request("a", "b", "", 404, 61_000_000_000L);
        PrometheusText read = PrometheusText.parse(metrics.render(empty()));
        assertThat(read.value("rpgapi_request_duration_seconds_bucket", "le", "0.005")).isEqualTo(1.0);
        assertThat(read.value("rpgapi_request_duration_seconds_bucket", "le", "0.05")).isEqualTo(1.0);
        assertThat(read.value("rpgapi_request_duration_seconds_bucket", "le", "0.1")).isEqualTo(2.0);
        assertThat(read.value("rpgapi_request_duration_seconds_bucket", "le", "60")).isEqualTo(2.0);
        assertThat(read.value("rpgapi_request_duration_seconds_bucket", "le", "+Inf")).isEqualTo(3.0);
        assertThat(read.value("rpgapi_request_duration_seconds_count")).isEqualTo(3.0);
        assertThat(read.value("rpgapi_request_duration_seconds_sum")).isCloseTo(61.073, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void seriesAreWrittenSortedByTheirLabels() {
        // Request series need operations that are served: those of the shop, for the tenant acme.
        Metrics metrics = gateway.metrics();
        metrics.request("acme", "test", "ordstatus", 500, 1);
        metrics.request("acme", "test", "ordstatus", 200, 1);
        metrics.request("acme", "test", "itemqty", 200, 1);
        metrics.request("acme", "prod", "ordstatus", 200, 1);
        metrics.request("", "", "", 404, 1);
        metrics.call("b", "e", "mock", Metrics.CallOutcome.OK, 1);
        metrics.call("a", "f", "mock", Metrics.CallOutcome.OK, 1);
        metrics.call("a", "e", "mock", Metrics.CallOutcome.TIMEOUT, 1);
        metrics.call("a", "e", "ibmi", Metrics.CallOutcome.OK, 1);
        metrics.call("a", "e", "mock", Metrics.CallOutcome.OK, 1);
        PrometheusText read = scrape(new Metrics.Snapshot(gateway.served(), true, List.of(pool("b", "e"), pool("a", "f"), pool("a", "e")), Optional.empty()));
        assertThat(read.named(REQUESTS)).extracting(s -> s.labels().get("tenant") + "/" + s.labels().get("environment") + "/" + s.labels().get("operation")
                + "/" + s.labels().get("status")).containsExactly("///404", "acme/prod/ordstatus/200", "acme/test/itemqty/200", "acme/test/ordstatus/200",
                "acme/test/ordstatus/500");
        assertThat(read.named("rpgapi_request_duration_seconds_count")).extracting(s -> s.labels().get("tenant") + "/" + s.labels().get("environment") + "/"
                + s.labels().get("operation")).containsExactly("//", "acme/prod/ordstatus", "acme/test/itemqty", "acme/test/ordstatus");
        assertThat(read.named("rpgapi_backend_calls_total")).extracting(s -> s.labels().get("tenant") + "/" + s.labels().get("environment") + "/"
                + s.labels().get("backend") + "/" + s.labels().get("outcome")).containsExactly("a/e/ibmi/ok", "a/e/mock/ok", "a/e/mock/timeout", "a/f/mock/ok",
                "b/e/mock/ok");
        assertThat(read.named("rpgapi_backend_call_duration_seconds_count")).extracting(s -> s.labels().get("tenant") + "/" + s.labels().get("environment")
                + "/" + s.labels().get("backend")).containsExactly("a/e/ibmi", "a/e/mock", "a/f/mock", "b/e/mock");
        assertThat(read.named("rpgapi_pool_connections")).extracting(s -> s.labels().get("tenant") + "/" + s.labels().get("environment")).containsExactly(
                "a/e", "a/e", "a/e", "a/f", "a/f", "a/f", "b/e", "b/e", "b/e");
    }

    private static Metrics.PoolGauge pool(String tenant, String environment) {
        return new Metrics.PoolGauge() {
            @Override
            public String tenant() {
                return tenant;
            }

            @Override
            public String environment() {
                return environment;
            }

            @Override
            public int inUse() {
                return 0;
            }

            @Override
            public int idle() {
                return 0;
            }

            @Override
            public int max() {
                return 1;
            }
        };
    }

    @Test
    void aRequestInThePipelineIsInFlight() {
        Metrics metrics = new Metrics();
        metrics.enter();
        metrics.enter();
        metrics.leave();
        assertThat(PrometheusText.parse(metrics.render(empty())).value("rpgapi_requests_in_flight")).isEqualTo(1.0);
    }

    @Test
    void aRequestAnsweredOutsideThePipelineHasAnAccessLineAndIsCountedNowhere() {
        // A read of /metrics is no request of the API (decision 157).
        List<String> lines = new ArrayList<>();
        Gateway outside = new Gateway(new ServedSet(Map.of(), List.of()), ai.generativearchitects.slay400.http.ReadLimits.defaults(), lines::add);
        outside.answered("GET", 200, "scrape-7");
        assertThat(lines).singleElement().asString().contains("\"status\":200").contains("\"correlationId\":\"scrape-7\"").doesNotContain("\"problems\"");
        assertThat(PrometheusText.parse(outside.metrics().render(empty())).named(REQUESTS)).isEmpty();
        // Nor is what the management listener refuses; what the API listener refuses is.
        outside.refused("POST", 405, "m-1", "method-not-allowed", false);
        outside.refused("GET", 431, "a-1", "headers-too-large", true);
        assertThat(lines).hasSize(3);
        assertThat(PrometheusText.parse(outside.metrics().render(empty())).named(REQUESTS)).singleElement()
                .satisfies(sample -> assertThat(sample.labels().get("status")).isEqualTo("431"));
    }

    @Test
    void theHealthChecksAreCountedInNoneOfTheThreeMetricsOfRequests() {
        gateway.handle(get("/acme/test/orders/1001/status"));
        String before = gateway.metrics().render(new Metrics.Snapshot(gateway.served(), true, List.of(), Optional.empty()));
        for (int i = 0; i < 25; i++) {
            gateway.handle(get("/health/live"));
            gateway.handle(get("/health/ready"));
        }
        gateway.ready(false);
        gateway.handle(get("/health/ready"));
        gateway.ready(true);
        String after = gateway.metrics().render(new Metrics.Snapshot(gateway.served(), true, List.of(), Optional.empty()));
        // The ten metrics of before, byte for byte; what follows them (the process, the JVM, the clock) moves by itself.
        assertThat(theTenOfBefore(after)).isEqualTo(theTenOfBefore(before));
        PrometheusText read = PrometheusText.parse(after);
        assertThat(read.named(REQUESTS)).singleElement().satisfies(sample -> assertThat(sample.labels().get("operation")).isEqualTo("ordstatus"));
        assertThat(read.value("rpgapi_request_duration_seconds_count", "operation", "")).isNull();
        assertThat(read.value("rpgapi_requests_in_flight")).isEqualTo(0.0);
    }

    private static String theTenOfBefore(String text) {
        return text.substring(0, text.indexOf("# HELP rpgapi_build_info"));
    }

    @Test
    void theDurationOfACallIsInSeconds() {
        Metrics metrics = new Metrics();
        metrics.call("a", "e", "mock", Metrics.CallOutcome.OK, 250_000_000L);
        metrics.call("a", "e", "mock", Metrics.CallOutcome.OK, 5_000_000L);
        PrometheusText read = PrometheusText.parse(metrics.render(empty()));
        assertThat(read.value("rpgapi_backend_call_duration_seconds_sum")).isCloseTo(0.255, org.assertj.core.data.Offset.offset(1e-12));
        // A value on a bound falls in that bucket: le is "less than or equal".
        assertThat(read.value("rpgapi_backend_call_duration_seconds_bucket", "le", "0.005")).isEqualTo(1.0);
        assertThat(read.value("rpgapi_backend_call_duration_seconds_bucket", "le", "0.25")).isEqualTo(2.0);
        assertThat(read.value("rpgapi_backend_call_duration_seconds_bucket", "le", "0.1")).isEqualTo(1.0);
    }

    @Test
    void labelValuesAreEscapedAsTheFormatAsks() {
        assertThat(Metrics.escape("a\\b\"c\nd")).isEqualTo("a\\\\b\\\"c\\nd");
        Metrics metrics = new Metrics();
        metrics.call("t\"1", "e\\2", "mock", Metrics.CallOutcome.OK, 1);
        String text = metrics.render(empty());
        assertThat(text).contains("tenant=\"t\\\"1\",environment=\"e\\\\2\"");
        assertThat(PrometheusText.parse(text).value("rpgapi_backend_calls_total", "tenant", "t\"1", "environment", "e\\2")).isEqualTo(1.0);
    }

    @Test
    void numbersAreWrittenWithoutAFractionWhenTheyHaveNone() {
        assertThat(Metrics.number(1)).isEqualTo("1");
        assertThat(Metrics.number(0.005)).isEqualTo("0.005");
        assertThat(Metrics.number(2.5)).isEqualTo("2.5");
    }

    @Test
    void theCatalogueHasTheTenMetricsOfBeforeAndThoseOfKickoffGateway19AfterThem() {
        assertThat(Metrics.CATALOGUE).extracting(Metrics.Metric::name).containsExactly("rpgapi_requests_total", "rpgapi_request_duration_seconds",
                "rpgapi_backend_calls_total", "rpgapi_backend_call_duration_seconds", "rpgapi_requests_in_flight", "rpgapi_pool_connections",
                "rpgapi_reloads_total", "rpgapi_bundle_info", "rpgapi_tls_certificate_expiry_seconds", "rpgapi_ready",
                "rpgapi_build_info", "rpgapi_start_time_seconds", "rpgapi_last_reload_timestamp_seconds", "rpgapi_operations",
                "rpgapi_last_reload_duration_seconds", "rpgapi_request_size_bytes", "rpgapi_response_size_bytes",
                "process_start_time_seconds", "process_cpu_seconds_total", "process_open_fds", "process_max_fds",
                "jvm_memory_used_bytes", "jvm_memory_committed_bytes", "jvm_memory_max_bytes", "jvm_gc_collection_seconds",
                "jvm_threads_current", "jvm_threads_daemon");
    }

    @Test
    void everyNameStartsWithRpgapiExceptTheStandardNamesOfTheProcessAndTheJvm() {
        assertThat(Metrics.CATALOGUE).extracting(Metrics.Metric::name)
                .allSatisfy(name -> assertThat(name.startsWith("rpgapi_") || name.startsWith("process_") || name.startsWith("jvm_")).as(name).isTrue());
        assertThat(Metrics.CATALOGUE).extracting(Metrics.Metric::name).filteredOn(name -> !name.startsWith("rpgapi_"))
                .containsExactly("process_start_time_seconds", "process_cpu_seconds_total", "process_open_fds", "process_max_fds",
                        "jvm_memory_used_bytes", "jvm_memory_committed_bytes", "jvm_memory_max_bytes", "jvm_gc_collection_seconds",
                        "jvm_threads_current", "jvm_threads_daemon");
        assertThat(Metrics.STANDARD_PREFIXES).containsExactly("process_", "jvm_");
    }
}
