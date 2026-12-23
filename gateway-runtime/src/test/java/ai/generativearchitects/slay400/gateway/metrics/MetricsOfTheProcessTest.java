package ai.generativearchitects.slay400.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.generativearchitects.slay400.gateway.Fixtures;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.gateway.pipeline.Gateway;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeRequest;
import ai.generativearchitects.slay400.gateway.pipeline.RuntimeResponse;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The metrics of gateway kickoff 19 (decision 179): which gateway runs and since when, the reloads, the operations, the sizes of
 * the bodies, and the process and the JVM under the names Prometheus clients for Java use. Everything with invented values and a
 * fixed clock, except the one test of the real reader of the JVM.
 */
class MetricsOfTheProcessTest {

    private static final Instant NOW = Instant.parse("2027-01-05T10:00:00Z");

    @TempDir
    Path dir;

    /** What a system that gives everything says. */
    private record Everything(long start) implements ProcessInfo {
        @Override
        public long startMillis() {
            return start;
        }

        @Override
        public OptionalDouble cpuSeconds() {
            return OptionalDouble.of(12.5);
        }

        @Override
        public OptionalLong openFds() {
            return OptionalLong.of(31);
        }

        @Override
        public OptionalLong maxFds() {
            return OptionalLong.of(1048576);
        }

        @Override
        public List<Memory> memory() {
            return List.of(new Memory("heap", 100, 200, OptionalLong.of(400)), new Memory("nonheap", 50, 60, OptionalLong.empty()));
        }

        @Override
        public List<Collector> collectors() {
            return List.of(new Collector("G1 Old Generation", 0, 0.0), new Collector("G1 Young Generation", 7, 0.125));
        }

        @Override
        public int threads() {
            return 25;
        }

        @Override
        public int daemonThreads() {
            return 20;
        }
    }

    /** What a system that gives the least says: no CPU time, no file descriptors, no limit anywhere, no collector. */
    private record Least() implements ProcessInfo {
        @Override
        public long startMillis() {
            return 1_700_000_000_123L;
        }

        @Override
        public OptionalDouble cpuSeconds() {
            return OptionalDouble.empty();
        }

        @Override
        public OptionalLong openFds() {
            return OptionalLong.empty();
        }

        @Override
        public OptionalLong maxFds() {
            return OptionalLong.empty();
        }

        @Override
        public List<Memory> memory() {
            return List.of(new Memory("heap", 1, 2, OptionalLong.empty()), new Memory("nonheap", 3, 4, OptionalLong.empty()));
        }

        @Override
        public List<Collector> collectors() {
            return List.of();
        }

        @Override
        public int threads() {
            return 1;
        }

        @Override
        public int daemonThreads() {
            return 0;
        }
    }

    private static Metrics metrics(ProcessInfo process) {
        return new Metrics(new BuildInfo("9.8.7", "abc123"), Clock.fixed(NOW, ZoneOffset.UTC), process);
    }

    private static Metrics.Snapshot empty() {
        return new Metrics.Snapshot(new ServedSet(Map.of(), List.of()), true, List.of(), Optional.empty());
    }

    private static PrometheusText scrape(Metrics metrics) {
        return PrometheusText.parse(metrics.render(empty()));
    }

    @Test
    void theBuildIsSaidAlwaysAsOne() {
        PrometheusText text = scrape(metrics(new Everything(1)));
        assertThat(text.value("rpgapi_build_info", "version", "9.8.7", "revision", "abc123")).isEqualTo(1.0);
        assertThat(text.named("rpgapi_build_info")).hasSize(1);
    }

    @Test
    void aBuildThatIsNotKnownIsUnknownAndNotMissing() {
        PrometheusText text = PrometheusText.parse(new Metrics().render(empty()));
        assertThat(text.value("rpgapi_build_info", "version", "unknown", "revision", "unknown")).isEqualTo(1.0);
        assertThat(BuildInfo.NONE).isEqualTo(new BuildInfo("unknown", "unknown"));
    }

    @Test
    void theBuildOfAClassThatIsNotInAJarIsNotKnown() {
        assertThat(BuildInfo.of(MetricsOfTheProcessTest.class)).isEqualTo(BuildInfo.NONE);
        assertThat(BuildInfo.of(String.class).revision()).isEqualTo("unknown");
    }

    @Test
    void theRevisionIsTheAttributeOfTheManifestAndAnEmptyOneIsUnknown() throws Exception {
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
        assertThat(BuildInfo.revision(manifest)).isNull();
        manifest.getMainAttributes().putValue("Implementation-Revision", "  ");
        assertThat(BuildInfo.revision(manifest)).isNull();
        manifest.getMainAttributes().putValue("Implementation-Revision", " 0123abc ");
        assertThat(BuildInfo.revision(manifest)).isEqualTo("0123abc");
    }

    @Test
    void theStartTimeIsTheSameInstantUnderBothNames() {
        PrometheusText text = scrape(metrics(new Least()));
        assertThat(text.value("rpgapi_start_time_seconds")).isEqualTo(1_700_000_000.123);
        assertThat(text.value("process_start_time_seconds")).isEqualTo(1_700_000_000.123);
    }

    @Test
    void aReloadIsDatedAndItsDurationIsKeptPerOutcomeAndAbsentUntilItHasHappened() {
        Metrics metrics = metrics(new Least());
        PrometheusText before = scrape(metrics);
        assertThat(before.named("rpgapi_last_reload_timestamp_seconds")).isEmpty();
        assertThat(before.named("rpgapi_last_reload_duration_seconds")).isEmpty();

        metrics.reload(Metrics.ReloadOutcome.SWITCHED, 2_500_000_000L);
        PrometheusText one = scrape(metrics);
        assertThat(one.value("rpgapi_last_reload_timestamp_seconds", "outcome", "switched")).isEqualTo((double) NOW.getEpochSecond());
        assertThat(one.value("rpgapi_last_reload_duration_seconds", "outcome", "switched")).isEqualTo(2.5);
        assertThat(one.value("rpgapi_last_reload_timestamp_seconds", "outcome", "refused")).isNull();
        assertThat(one.value("rpgapi_last_reload_duration_seconds", "outcome", "failed")).isNull();
        assertThat(one.value("rpgapi_reloads_total", "outcome", "switched")).isEqualTo(1.0);

        metrics.reload(Metrics.ReloadOutcome.SWITCHED, 40_000_000L);
        metrics.reload(Metrics.ReloadOutcome.REFUSED, 1_000_000L);
        PrometheusText two = scrape(metrics);
        assertThat(two.value("rpgapi_last_reload_duration_seconds", "outcome", "switched")).isEqualTo(0.04);
        assertThat(two.value("rpgapi_last_reload_duration_seconds", "outcome", "refused")).isEqualTo(0.001);
        assertThat(two.value("rpgapi_reloads_total", "outcome", "switched")).isEqualTo(2.0);
    }

    @Test
    void numbersAreWrittenAsTheFormatAsksAtTheLimitsOfWhatIsWrittenWithoutAFraction() {
        assertThat(Metrics.number(1e15)).isEqualTo("1.0E15");
        assertThat(Metrics.number(999_999_999_999_999.0)).isEqualTo("999999999999999");
        assertThat(Metrics.number(-3)).isEqualTo("-3");
        assertThat(Metrics.number(Double.POSITIVE_INFINITY)).isEqualTo("Infinity");
        assertThat(Metrics.number(0.0075)).isEqualTo("0.0075");
    }

    @Test
    void aReloadWithoutAMeasuredDurationIsDatedAndHasNoDuration() {
        Metrics metrics = metrics(new Least());
        metrics.reload(Metrics.ReloadOutcome.FAILED);
        PrometheusText text = scrape(metrics);
        assertThat(text.value("rpgapi_last_reload_timestamp_seconds", "outcome", "failed")).isEqualTo((double) NOW.getEpochSecond());
        assertThat(text.named("rpgapi_last_reload_duration_seconds")).isEmpty();
        assertThat(metrics.render(empty())).doesNotContain("rpgapi_last_reload_duration_seconds");
    }

    @Test
    void aNegativeDurationIsWrittenAsZeroNotAsANegativeNumber() {
        Metrics metrics = metrics(new Least());
        metrics.reload(Metrics.ReloadOutcome.SWITCHED, -5);
        assertThat(scrape(metrics).value("rpgapi_last_reload_duration_seconds", "outcome", "switched")).isEqualTo(0.0);
    }

    @Test
    void theOperationsServedAreCountedByTenantAndFollowAReload() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        Gateway gateway = result.started().orElseThrow().gateway();
        long expected = gateway.served().tenants().get("acme").operations().size();
        assertThat(expected).isGreaterThan(0);
        PrometheusText text = PrometheusText.parse(gateway.metrics().render(
                new Metrics.Snapshot(gateway.served(), gateway.ready(), List.of(), Optional.empty())));
        assertThat(text.value("rpgapi_operations", "tenant", "acme")).isEqualTo((double) expected);
        assertThat(text.named("rpgapi_operations")).hasSize(gateway.served().tenants().size());
        gateway.serve(new ServedSet(Map.of(), List.of()));
        assertThat(PrometheusText.parse(gateway.metrics().render(
                new Metrics.Snapshot(gateway.served(), gateway.ready(), List.of(), Optional.empty()))).named("rpgapi_operations")).isEmpty();
    }

    @Test
    void anOperationWithoutOperationsIsStillCountedAsZero() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        Gateway gateway = result.started().orElseThrow().gateway();
        ai.generativearchitects.slay400.gateway.pipeline.TenantRuntime acme = gateway.served().tenants().get("acme");
        ai.generativearchitects.slay400.gateway.pipeline.TenantRuntime without = new ai.generativearchitects.slay400.gateway.pipeline.TenantRuntime(
                "acme", acme.routes(), Map.of(), acme.environments(), acme.descriptions());
        ServedSet set = new ServedSet(Map.of("acme", without), List.of());
        PrometheusText text = PrometheusText.parse(gateway.metrics().render(new Metrics.Snapshot(set, true, List.of(), Optional.empty())));
        assertThat(text.value("rpgapi_operations", "tenant", "acme")).isEqualTo(0.0);
    }

    @Test
    void theSizesOfAnOperationThatIsNoLongerServedAreNotWrittenAndTheOthersAreSortedByTheirLabels() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        Gateway gateway = result.started().orElseThrow().gateway();
        Metrics metrics = gateway.metrics();
        metrics.request("acme", "test", "ordstatus", 200, 1, 10, 20);
        metrics.request("acme", "prod", "ordstatus", 200, 1, 10, 20);
        metrics.request("acme", "test", "itemqty", 200, 1, 10, 20);
        metrics.request("", "", "", 404, 1, 0, 5);
        metrics.request("acme", "test", "removed", 200, 1, 10, 20);
        PrometheusText text = PrometheusText.parse(metrics.render(new Metrics.Snapshot(gateway.served(), true, List.of(), Optional.empty())));
        for (String name : List.of("rpgapi_request_size_bytes_count", "rpgapi_response_size_bytes_count")) {
            assertThat(text.named(name)).extracting(sample -> sample.labels().get("tenant") + "/" + sample.labels().get("environment") + "/"
                    + sample.labels().get("operation")).containsExactly("//", "acme/prod/ordstatus", "acme/test/itemqty", "acme/test/ordstatus");
        }
    }

    @Test
    void theSizesAreObservedWithTheLabelsAndTheRequestsOfTheDuration() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        Gateway gateway = result.started().orElseThrow().gateway();
        gateway.ready(true);
        RuntimeResponse first = gateway.handle(new RuntimeRequest("GET", "/acme/test/orders/1001/status", Map.of(), Map.of(), Optional.empty(), () -> new byte[0]));
        gateway.handle(new RuntimeRequest("GET", "/acme/test/orders/1001/status", Map.of(), Map.of(), Optional.empty(), () -> new byte[0]));
        gateway.handle(new RuntimeRequest("GET", "/acme/test/nowhere", Map.of(), Map.of(), Optional.empty(), () -> new byte[0]));
        PrometheusText text = PrometheusText.parse(gateway.metrics().render(
                new Metrics.Snapshot(gateway.served(), gateway.ready(), List.of(), Optional.empty())));
        for (String name : List.of("rpgapi_request_size_bytes", "rpgapi_response_size_bytes")) {
            assertThat(text.value(name + "_count", "tenant", "acme", "environment", "test", "operation", "ordstatus")).isEqualTo(2.0);
            assertThat(text.value(name + "_count", "tenant", "acme", "environment", "test", "operation", "")).isEqualTo(1.0);
            assertThat(text.named(name + "_count")).hasSameSizeAs(text.named("rpgapi_request_duration_seconds_count"));
        }
        assertThat(text.value("rpgapi_request_size_bytes_sum", "operation", "ordstatus")).isEqualTo(0.0);
        assertThat(text.value("rpgapi_response_size_bytes_sum", "operation", "ordstatus")).isEqualTo(2.0 * first.bodyLength());
        assertThat(first.bodyLength()).isGreaterThan(0);
    }

    @Test
    void aBodyThatTheRequestCarriedIsMeasuredWhereTheBucketsSay() {
        Metrics metrics = metrics(new Least());
        metrics.request("acme", "test", "ordstatus", 200, 1_000_000L, 128, 129);
        metrics.request("acme", "test", "ordstatus", 200, 1_000_000L, 2_097_152, 8_388_609);
        metrics.request("acme", "test", "ordstatus", 200, 1_000_000L, 0, 0);
        PrometheusText text = PrometheusText.parse(metrics.render(new Metrics.Snapshot(servedAcme(), true, List.of(), Optional.empty())));
        // 128 is within the first bucket (le is inclusive); 129 is in the second.
        assertThat(text.value("rpgapi_request_size_bytes_bucket", "le", "128")).isEqualTo(2.0);
        assertThat(text.value("rpgapi_response_size_bytes_bucket", "le", "128")).isEqualTo(1.0);
        assertThat(text.value("rpgapi_response_size_bytes_bucket", "le", "512")).isEqualTo(2.0);
        // The largest default body is in the bucket of 2 MiB; one byte over the step beyond is in +Inf only.
        assertThat(text.value("rpgapi_request_size_bytes_bucket", "le", "2097152")).isEqualTo(3.0);
        assertThat(text.value("rpgapi_response_size_bytes_bucket", "le", "8388608")).isEqualTo(2.0);
        assertThat(text.value("rpgapi_response_size_bytes_bucket", "le", "+Inf")).isEqualTo(3.0);
        assertThat(text.value("rpgapi_request_size_bytes_sum")).isEqualTo(128.0 + 2_097_152);
        assertThat(Metrics.SIZE_BUCKETS).startsWith(128).endsWith(8_388_608).hasSize(9);
    }

    private ServedSet servedAcme() {
        Gateway gateway = Fixtures.start(dir, new ArrayList<>()).started().orElseThrow().gateway();
        return gateway.served();
    }

    @Test
    void bucketsAreOfSizesOrOfSecondsAndOnlyOfAHistogram() {
        assertThat(Metrics.bucketsOf("rpgapi_request_size_bytes")).isSameAs(Metrics.SIZE_BUCKETS);
        assertThat(Metrics.bucketsOf("rpgapi_response_size_bytes")).isSameAs(Metrics.SIZE_BUCKETS);
        assertThat(Metrics.bucketsOf("rpgapi_request_duration_seconds")).isSameAs(Metrics.BUCKETS);
        assertThatThrownBy(() -> Metrics.bucketsOf("rpgapi_ready")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Metrics.bucketsOf("nothing")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatTheSystemGivesIsWrittenUnderTheNamesOfPrometheusClientsForJava() {
        PrometheusText text = scrape(metrics(new Everything(1_700_000_000_000L)));
        assertThat(text.value("process_cpu_seconds_total")).isEqualTo(12.5);
        assertThat(text.value("process_open_fds")).isEqualTo(31.0);
        assertThat(text.value("process_max_fds")).isEqualTo(1048576.0);
        assertThat(text.value("jvm_memory_used_bytes", "area", "heap")).isEqualTo(100.0);
        assertThat(text.value("jvm_memory_committed_bytes", "area", "nonheap")).isEqualTo(60.0);
        assertThat(text.value("jvm_memory_max_bytes", "area", "heap")).isEqualTo(400.0);
        // A limit the JVM does not give is left out, not -1 and not 0.
        assertThat(text.value("jvm_memory_max_bytes", "area", "nonheap")).isNull();
        assertThat(text.value("jvm_gc_collection_seconds_count", "gc", "G1 Young Generation")).isEqualTo(7.0);
        assertThat(text.value("jvm_gc_collection_seconds_sum", "gc", "G1 Young Generation")).isEqualTo(0.125);
        assertThat(text.value("jvm_gc_collection_seconds_count", "gc", "G1 Old Generation")).isEqualTo(0.0);
        assertThat(text.value("jvm_threads_current")).isEqualTo(25.0);
        assertThat(text.value("jvm_threads_daemon")).isEqualTo(20.0);
    }

    @Test
    void whatTheSystemDoesNotGiveIsAbsentNeverZeroOrMinusOne() {
        String raw = metrics(new Least()).render(empty());
        PrometheusText text = PrometheusText.parse(raw);
        for (String name : List.of("process_cpu_seconds_total", "process_open_fds", "process_max_fds", "jvm_memory_max_bytes",
                "jvm_gc_collection_seconds_count", "jvm_gc_collection_seconds_sum")) {
            assertThat(text.named(name)).as(name).isEmpty();
            assertThat(raw).as("no header of " + name).doesNotContain("# TYPE " + name.replace("_count", "").replace("_sum", "") + " ");
        }
        assertThat(raw).doesNotContain(" -1\n");
        // What it does give is there.
        assertThat(text.value("jvm_memory_used_bytes", "area", "heap")).isEqualTo(1.0);
        assertThat(text.value("jvm_threads_current")).isEqualTo(1.0);
        assertThat(text.value("jvm_threads_daemon")).isEqualTo(0.0);
    }

    @Test
    void theMetricsAreWrittenAlsoWhileTheGatewayIsNotReady() {
        Metrics.Snapshot notReady = new Metrics.Snapshot(new ServedSet(Map.of(), List.of()), false, List.of(), Optional.empty());
        PrometheusText text = PrometheusText.parse(metrics(new Everything(1)).render(notReady));
        assertThat(text.value("rpgapi_ready")).isEqualTo(0.0);
        assertThat(text.value("rpgapi_build_info", "version", "9.8.7")).isEqualTo(1.0);
        assertThat(text.value("jvm_threads_current")).isEqualTo(25.0);
    }

    @Test
    void theMetricsOfBeforeAreWrittenAsTheyWereAndTheNewOnesFollowThem() {
        String raw = metrics(new Least()).render(empty());
        String before = raw.substring(0, raw.indexOf("# HELP rpgapi_build_info"));
        assertThat(before).isEqualTo("""
                # HELP rpgapi_requests_total Requests to the API, by tenant, environment and operation as matched, and HTTP status; empty labels for a request that matched nothing or that the API listener refused.
                # TYPE rpgapi_requests_total counter
                # HELP rpgapi_request_duration_seconds Time from the arrival of a request at the pipeline to its answer, in seconds.
                # TYPE rpgapi_request_duration_seconds histogram
                # HELP rpgapi_backend_calls_total Calls of a program, by backend (mock, ibmi) and outcome (ok, program_error, timeout, connection, other).
                # TYPE rpgapi_backend_calls_total counter
                # HELP rpgapi_backend_call_duration_seconds Time a call of a program took, in seconds.
                # TYPE rpgapi_backend_call_duration_seconds histogram
                # HELP rpgapi_requests_in_flight Requests in the pipeline now.
                # TYPE rpgapi_requests_in_flight gauge
                rpgapi_requests_in_flight 0
                # HELP rpgapi_pool_connections Connections of the pool of an ibmi environment, by state: in_use, idle, max.
                # TYPE rpgapi_pool_connections gauge
                # HELP rpgapi_reloads_total Reloads of the bundle files, by outcome: switched, refused, failed.
                # TYPE rpgapi_reloads_total counter
                rpgapi_reloads_total{outcome="switched"} 0
                rpgapi_reloads_total{outcome="refused"} 0
                rpgapi_reloads_total{outcome="failed"} 0
                # HELP rpgapi_bundle_info The bundles served now, always 1.
                # TYPE rpgapi_bundle_info gauge
                # HELP rpgapi_ready 1 while /health/ready answers 200, otherwise 0.
                # TYPE rpgapi_ready gauge
                rpgapi_ready 1
                """);
    }

    @Test
    void noLabelOrValueComesFromARequest() {
        StartResult result = Fixtures.start(dir, new ArrayList<>());
        Gateway gateway = result.started().orElseThrow().gateway();
        gateway.ready(true);
        String hostile = "/acme/test/orders/1001/status?x=SECRET-QUERY";
        gateway.handle(new RuntimeRequest("GET", hostile, Map.of("Authorization", List.of("Bearer SECRET-TOKEN"), "Host", List.of("evil.example")), Map.of(), Optional.empty(), () -> new byte[0]));
        gateway.handle(new RuntimeRequest("GET", "/SECRET-TENANT/x/SECRET-PATH", Map.of("User-Agent", List.of("SECRET-AGENT")), Map.of(), Optional.empty(), () -> new byte[0]));
        String raw = gateway.metrics().render(new Metrics.Snapshot(gateway.served(), true, List.of(), Optional.empty()));
        assertThat(raw.toLowerCase(Locale.ROOT)).doesNotContain("secret").doesNotContain("evil.example");
        assertThat(PrometheusText.parse(raw).named("rpgapi_operations")).extracting(s -> s.labels().get("tenant")).containsExactly("acme");
    }

    /** The real reader: what this system gives, and what it does not, said per system (kickoff gateway 19, acceptance criteria). */
    @Test
    void theRealJvmGivesWhatThisSystemHasAndLeavesOutWhatItHasNot() {
        JvmProcess jvm = new JvmProcess();
        assertThat(jvm.startMillis()).isBetween(1_700_000_000_000L, System.currentTimeMillis());
        assertThat(jvm.threads()).isGreaterThanOrEqualTo(1);
        assertThat(jvm.daemonThreads()).isBetween(0, jvm.threads());
        assertThat(jvm.memory()).extracting(ProcessInfo.Memory::area).containsExactly("heap", "nonheap");
        ProcessInfo.Memory heap = jvm.memory().get(0);
        assertThat(heap.used()).isPositive();
        assertThat(heap.committed()).isPositive();
        // The JVM of the tests has a maximum heap size; where one gives none, it would be empty, never -1.
        assertThat(heap.max()).isPresent();
        assertThat(heap.max().getAsLong()).isPositive();
        assertThat(jvm.collectors()).isNotEmpty().allSatisfy(c -> {
            assertThat(c.name()).isNotBlank();
            assertThat(c.collections()).isGreaterThanOrEqualTo(0);
            assertThat(c.seconds()).isGreaterThanOrEqualTo(0.0);
        });
        assertThat(jvm.cpuSeconds()).isPresent();
        assertThat(jvm.cpuSeconds().getAsDouble()).isGreaterThan(0.0);
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");
        if (windows) {
            // Windows has no file descriptors to count: both are left out.
            assertThat(jvm.openFds()).isEmpty();
            assertThat(jvm.maxFds()).isEmpty();
        } else {
            assertThat(jvm.openFds()).isPresent();
            assertThat(jvm.openFds().getAsLong()).isPositive();
            assertThat(jvm.maxFds()).isPresent();
            assertThat(jvm.maxFds().getAsLong()).isGreaterThanOrEqualTo(jvm.openFds().getAsLong());
        }
        // And the scrape of it parses and says the same.
        PrometheusText text = PrometheusText.parse(new Metrics().render(empty()));
        assertThat(text.named("process_open_fds").isEmpty()).isEqualTo(windows);
        assertThat(text.named("process_max_fds").isEmpty()).isEqualTo(windows);
        assertThat(text.value("jvm_memory_max_bytes", "area", "heap")).isPositive();
        assertThat(text.named("jvm_gc_collection_seconds_count")).isNotEmpty();
        assertThat(text.value("process_cpu_seconds_total")).isPositive();
    }
}
