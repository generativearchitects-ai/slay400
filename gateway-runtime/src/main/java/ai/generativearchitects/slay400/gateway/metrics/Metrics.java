package ai.generativearchitects.slay400.gateway.metrics;

import ai.generativearchitects.slay400.gateway.pipeline.CompiledOperation;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * The metrics of the gateway (kickoff 08, Part C, and kickoff 11, Part B), kept in memory and written by hand in the Prometheus
 * text exposition format 0.0.4. No metrics library: the set is small and fixed ({@link #CATALOGUE}).
 *
 * <p><b>Labels come from the configuration and the bundles, never from a request.</b> The pipeline passes a tenant, environment
 * and operation only once it has matched them; an unknown tenant or environment and an unmatched route are counted under empty
 * labels. No path, query, header, body or value of a parameter, user or host name is ever a label or a value.
 *
 * <p><b>The request path</b> does a map lookup and a few atomic additions per request: one series of {@code requests_total},
 * the bucket, sum and count of one histogram, the gauge of requests in flight, and for a call one series and one histogram of
 * the backend. Nothing takes a lock. Writing {@code /metrics} reads the same adders and takes no lock a request waits for.
 *
 * <p><b>After a reload,</b> the series of operations that are no longer served are left out of what is written; the counters of
 * those still served keep their values.
 */
public final class Metrics {

    /** The kinds of a metric, as the exposition format names them. */
    public enum Type {
        COUNTER("counter"), GAUGE("gauge"), HISTOGRAM("histogram"), SUMMARY("summary");

        private final String word;

        Type(String word) {
            this.word = word;
        }

        /** The word of the format. */
        public String word() {
            return word;
        }
    }

    /**
     * One metric: its name, type, labels and meaning. The catalogue is the one source of the {@code # HELP} and {@code # TYPE} lines
     * and of the reference page.
     */
    public record Metric(String name, Type type, List<String> labels, String help) {
        /** @throws NullPointerException if an argument is {@code null} */
        public Metric {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            labels = List.copyOf(labels);
            Objects.requireNonNull(help, "help");
        }
    }

    /**
     * The prefix of the metrics of the gateway: the bundle file type, not the product name (decision 82). The metrics of the
     * process and of the JVM ({@link #STANDARD_PREFIXES}) are the only ones that do not have it.
     */
    public static final String PREFIX = "rpgapi_";

    /**
     * The prefixes of the metrics of the process and of the JVM, which carry the names that Prometheus clients for Java give them
     * ({@code process_cpu_seconds_total}, {@code jvm_memory_used_bytes}, ...), so that the dashboards and alerts made for a JVM work
     * unchanged (decision 179). No other name is without {@link #PREFIX}.
     */
    public static final List<String> STANDARD_PREFIXES = List.of("process_", "jvm_");

    /**
     * The upper bounds, in bytes, of the buckets of the two histograms of sizes: from 128 bytes, in steps of four, to 2 MiB, the
     * largest body the listener accepts by default, and one step beyond, 8 MiB; a larger body or answer falls in {@code +Inf}.
     * Fixed, so that two gateways can be compared.
     */
    public static final double[] SIZE_BUCKETS = {128, 512, 2_048, 8_192, 32_768, 131_072, 524_288, 2_097_152, 8_388_608};

    /**
     * The upper bounds, in seconds, of the buckets of both histograms: from 5 ms, which a mock answers within, to 60 s, twice the
     * default call timeout of 30 s; a longer call or request falls in {@code +Inf}. Fixed, so that two gateways can be compared.
     */
    public static final double[] BUCKETS = {0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30, 60};

    /** The outcome of a call of a backend. */
    public enum CallOutcome {
        /** The program answered, without its error convention set. */
        OK("ok"),
        /** The program answered with its own business error, through its error convention. */
        PROGRAM_ERROR("program_error"),
        /** The call did not answer within the call timeout of its environment. */
        TIMEOUT("timeout"),
        /** No connection: the system was not reachable, every connection was in use, or the sign-on was refused. */
        CONNECTION("connection"),
        /** Any other failure: the program was missing, an escape message, a broken connection. */
        OTHER("other");

        private final String label;

        CallOutcome(String label) {
            this.label = label;
        }

        /** The value of the label {@code outcome}. */
        public String label() {
            return label;
        }
    }

    /** The outcome of a reload. */
    public enum ReloadOutcome {
        /** A new set of bundles is served. */
        SWITCHED("switched"),
        /** A changed set was checked and refused; the running set stays. */
        REFUSED("refused"),
        /** The bundle files could not be polled or loaded at all. */
        FAILED("failed");

        private final String label;

        ReloadOutcome(String label) {
            this.label = label;
        }

        /** The value of the label {@code outcome}. */
        public String label() {
            return label;
        }
    }

    /** Every metric the gateway writes, in the order it writes them. */
    public static final List<Metric> CATALOGUE = List.of(
            new Metric(PREFIX + "requests_total", Type.COUNTER, List.of("tenant", "environment", "operation", "status"),
                    "Requests to the API, by tenant, environment and operation as matched, and HTTP status; empty labels for a request that matched nothing or that the API listener refused."),
            new Metric(PREFIX + "request_duration_seconds", Type.HISTOGRAM, List.of("tenant", "environment", "operation"),
                    "Time from the arrival of a request at the pipeline to its answer, in seconds."),
            new Metric(PREFIX + "backend_calls_total", Type.COUNTER, List.of("tenant", "environment", "backend", "outcome"),
                    "Calls of a program, by backend (mock, ibmi) and outcome (ok, program_error, timeout, connection, other)."),
            new Metric(PREFIX + "backend_call_duration_seconds", Type.HISTOGRAM, List.of("tenant", "environment", "backend"),
                    "Time a call of a program took, in seconds."),
            new Metric(PREFIX + "requests_in_flight", Type.GAUGE, List.of(), "Requests in the pipeline now."),
            new Metric(PREFIX + "pool_connections", Type.GAUGE, List.of("tenant", "environment", "state"),
                    "Connections of the pool of an ibmi environment, by state: in_use, idle, max."),
            new Metric(PREFIX + "reloads_total", Type.COUNTER, List.of("outcome"),
                    "Reloads of the bundle files, by outcome: switched, refused, failed."),
            new Metric(PREFIX + "bundle_info", Type.GAUGE, List.of("tenant", "name", "version"), "The bundles served now, always 1."),
            new Metric(PREFIX + "tls_certificate_expiry_seconds", Type.GAUGE, List.of(),
                    "When the certificate of the API listener expires, in seconds since 1970-01-01T00:00:00Z; only with TLS."),
            new Metric(PREFIX + "ready", Type.GAUGE, List.of(), "1 while /health/ready answers 200, otherwise 0."),
            // Kickoff gateway 19 (decision 179): which gateway runs and since when.
            new Metric(PREFIX + "build_info", Type.GAUGE, List.of("version", "revision"),
                    "The version of the gateway and the commit it was built from (unknown where the build does not know it), always 1."),
            new Metric(PREFIX + "start_time_seconds", Type.GAUGE, List.of(),
                    "When the gateway started, in seconds since 1970-01-01T00:00:00Z."),
            new Metric(PREFIX + "last_reload_timestamp_seconds", Type.GAUGE, List.of("outcome"),
                    "When the bundles were last reloaded with this outcome (switched, refused, failed), in seconds since 1970-01-01T00:00:00Z; absent until it has happened."),
            new Metric(PREFIX + "operations", Type.GAUGE, List.of("tenant"), "The operations served now, by tenant."),
            new Metric(PREFIX + "last_reload_duration_seconds", Type.GAUGE, List.of("outcome"),
                    "How long the last reload with this outcome took, in seconds, from the moment the changed files were seen at rest to the switch or the refusal; absent until it has happened."),
            // The sizes of the bodies, as the duration is: the same requests, the same labels.
            new Metric(PREFIX + "request_size_bytes", Type.HISTOGRAM, List.of("tenant", "environment", "operation"),
                    "The size of the body of a request to the API, in bytes; 0 for a request without a body or whose body was not read."),
            new Metric(PREFIX + "response_size_bytes", Type.HISTOGRAM, List.of("tenant", "environment", "operation"),
                    "The size of the body of the answer to a request to the API, in bytes."),
            // The process and the JVM, under the names Prometheus clients for Java use (decision 179).
            new Metric("process_start_time_seconds", Type.GAUGE, List.of(),
                    "Start time of the process since unix epoch in seconds."),
            new Metric("process_cpu_seconds_total", Type.COUNTER, List.of(), "Total user and system CPU time spent in seconds."),
            new Metric("process_open_fds", Type.GAUGE, List.of(), "Number of open file descriptors; only where the system gives it."),
            new Metric("process_max_fds", Type.GAUGE, List.of(), "Maximum number of open file descriptors; only where the system gives it."),
            new Metric("jvm_memory_used_bytes", Type.GAUGE, List.of("area"), "Used bytes of a given JVM memory area."),
            new Metric("jvm_memory_committed_bytes", Type.GAUGE, List.of("area"), "Committed (bytes) of a given JVM memory area."),
            new Metric("jvm_memory_max_bytes", Type.GAUGE, List.of("area"),
                    "Max (bytes) of a given JVM memory area; absent where the JVM gives no limit."),
            new Metric("jvm_gc_collection_seconds", Type.SUMMARY, List.of("gc"),
                    "Time spent in a given JVM garbage collector in seconds."),
            new Metric("jvm_threads_current", Type.GAUGE, List.of(), "Current thread count of a JVM."),
            new Metric("jvm_threads_daemon", Type.GAUGE, List.of(), "Daemon thread count of a JVM."));

    private static final Map<String, Metric> BY_NAME = new java.util.HashMap<>();

    static {
        for (Metric metric : CATALOGUE) {
            BY_NAME.put(metric.name(), metric);
        }
    }

    /** The upper bounds of the buckets of a histogram of the catalogue: sizes in bytes, otherwise durations in seconds. */
    public static double[] bucketsOf(String metric) {
        Metric found = BY_NAME.get(metric);
        if (found == null || found.type() != Type.HISTOGRAM) {
            throw new IllegalArgumentException("not a histogram of the catalogue: " + metric);
        }
        return metric.endsWith("_bytes") ? SIZE_BUCKETS : BUCKETS;
    }

    /** What the gateway knows only when {@code /metrics} is read. */
    public record Snapshot(ServedSet served, boolean ready, List<PoolGauge> pools, Optional<Instant> certificateNotAfter) {
        /** @throws NullPointerException if an argument is {@code null} */
        public Snapshot {
            Objects.requireNonNull(served, "served");
            pools = List.copyOf(pools);
            Objects.requireNonNull(certificateNotAfter, "certificateNotAfter");
        }
    }

    /** The connections of the pool of one environment, read when {@code /metrics} is written. */
    public interface PoolGauge {
        /** The tenant. */
        String tenant();

        /** The environment. */
        String environment();

        /** Connections lent to a call now. */
        int inUse();

        /** Connections open and free now. */
        int idle();

        /** The most connections the pool opens. */
        int max();
    }

    private record RequestKey(String tenant, String environment, String operation, int status) {
    }

    private record OperationKey(String tenant, String environment, String operation) {
    }

    private record CallKey(String tenant, String environment, String backend, String outcome) {
    }

    private record BackendKey(String tenant, String environment, String backend) {
    }

    /**
     * A histogram with the {@link #BUCKETS}: one adder per bucket, not cumulative, and the sum. It has no count of its own:
     * {@code _count} is written as the {@code +Inf} bucket of the same pass, so that the two always agree in one read (review of
     * PR #15).
     */
    private static final class Histogram {
        final double[] bounds;
        final LongAdder[] buckets;
        final DoubleAdder sum = new DoubleAdder();

        Histogram() {
            this(BUCKETS);
        }

        Histogram(double[] bounds) {
            this.bounds = bounds;
            buckets = new LongAdder[bounds.length + 1];
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongAdder();
            }
        }

        void observe(double value) {
            int i = 0;
            while (i < bounds.length && value > bounds[i]) {
                i++;
            }
            buckets[i].increment();
            sum.add(value);
        }
    }

    /** How a reload with one outcome last ended: when, and how long it took where that was measured. */
    private record LastReload(Instant at, OptionalLong nanos) {
    }

    private final Map<RequestKey, LongAdder> requests = new ConcurrentHashMap<>();
    private final Map<OperationKey, Histogram> requestDurations = new ConcurrentHashMap<>();
    private final Map<CallKey, LongAdder> calls = new ConcurrentHashMap<>();
    private final Map<BackendKey, Histogram> callDurations = new ConcurrentHashMap<>();
    private final LongAdder inFlight = new LongAdder();
    private final Map<ReloadOutcome, LongAdder> reloads = new EnumMap<>(ReloadOutcome.class);
    private final Map<OperationKey, Histogram> requestSizes = new ConcurrentHashMap<>();
    private final Map<OperationKey, Histogram> responseSizes = new ConcurrentHashMap<>();
    private final Map<ReloadOutcome, AtomicReference<LastReload>> lastReloads = new EnumMap<>(ReloadOutcome.class);
    private final BuildInfo build;
    private final Clock clock;
    private final ProcessInfo process;

    /** Empty metrics, for a build that is not known, with the clock and the JVM of this process. */
    public Metrics() {
        this(BuildInfo.NONE);
    }

    /** Empty metrics for this build, with the clock and the JVM of this process. */
    public Metrics(BuildInfo build) {
        this(build, Clock.systemUTC(), new JvmProcess());
    }

    /**
     * Empty metrics.
     *
     * @param build   which gateway runs
     * @param clock   tells when a reload ended
     * @param process what the process and the JVM say about themselves when {@code /metrics} is read
     */
    public Metrics(BuildInfo build, Clock clock, ProcessInfo process) {
        this.build = Objects.requireNonNull(build, "build");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.process = Objects.requireNonNull(process, "process");
        for (ReloadOutcome outcome : ReloadOutcome.values()) {
            reloads.put(outcome, new LongAdder());
            lastReloads.put(outcome, new AtomicReference<>());
        }
    }

    /**
     * A request answered by the pipeline. Empty texts for what was not matched.
     *
     * @param nanos how long it took, in nanoseconds
     */
    public void request(String tenant, String environment, String operation, int status, long nanos) {
        request(tenant, environment, operation, status, nanos, 0, 0);
    }

    /**
     * A request answered by the pipeline, with the sizes of the body it carried and of the body of its answer, which are numbers
     * observed and never labels. Counted with the same labels as its duration, so the histograms of sizes count the same requests.
     *
     * @param nanos         how long it took, in nanoseconds
     * @param requestBytes  the bytes of the body of the request that the pipeline read; 0 if it read none
     * @param responseBytes the bytes of the body of the answer
     */
    public void request(String tenant, String environment, String operation, int status, long nanos, long requestBytes, long responseBytes) {
        OperationKey key = new OperationKey(tenant, environment, operation);
        requests.computeIfAbsent(new RequestKey(tenant, environment, operation, status), k -> new LongAdder()).increment();
        requestDurations.computeIfAbsent(key, k -> new Histogram()).observe(nanos / 1e9);
        requestSizes.computeIfAbsent(key, k -> new Histogram(SIZE_BUCKETS)).observe(requestBytes);
        responseSizes.computeIfAbsent(key, k -> new Histogram(SIZE_BUCKETS)).observe(responseBytes);
    }

    /**
     * A request to the API that the API listener refused before the pipeline saw it: counted under empty labels, with its status,
     * and no duration. What the management listener answers is not counted (decision 157).
     */
    public void outside(int status) {
        requests.computeIfAbsent(new RequestKey("", "", "", status), key -> new LongAdder()).increment();
    }

    /**
     * A call of a program.
     *
     * @param backend the backend of the environment, {@code mock} or {@code ibmi}
     * @param nanos   how long it took, in nanoseconds
     */
    public void call(String tenant, String environment, String backend, CallOutcome outcome, long nanos) {
        calls.computeIfAbsent(new CallKey(tenant, environment, backend, outcome.label()), key -> new LongAdder()).increment();
        callDurations.computeIfAbsent(new BackendKey(tenant, environment, backend), key -> new Histogram()).observe(nanos / 1e9);
    }

    /** A request enters the pipeline. */
    public void enter() {
        inFlight.increment();
    }

    /** A request leaves the pipeline. */
    public void leave() {
        inFlight.decrement();
    }

    /** A reload ended this way, without a duration that was measured: counted and dated; the duration of this outcome is then not written. */
    public void reload(ReloadOutcome outcome) {
        reloads.get(outcome).increment();
        lastReloads.get(outcome).set(new LastReload(clock.instant(), OptionalLong.empty()));
    }

    /**
     * A reload ended this way after this long: counted, dated, and its duration kept as the last one of this outcome.
     *
     * @param nanos from the moment the changed files were seen at rest to the switch or the refusal, in nanoseconds
     */
    public void reload(ReloadOutcome outcome, long nanos) {
        reloads.get(outcome).increment();
        lastReloads.get(outcome).set(new LastReload(clock.instant(), OptionalLong.of(Math.max(0, nanos))));
    }

    /** The metrics in the Prometheus text exposition format 0.0.4, with what only the moment of reading knows. */
    public String render(Snapshot snapshot) {
        Set<String> served = new HashSet<>();
        snapshot.served().tenants().forEach((tenant, runtime) -> {
            for (CompiledOperation compiled : runtime.operations().values()) {
                served.add(tenant + "\0" + compiled.operation().id());
            }
        });
        StringBuilder out = new StringBuilder(4096);

        header(out, 0);
        requests.entrySet().stream().filter(e -> isServed(served, e.getKey().tenant(), e.getKey().operation()))
                .sorted(Comparator.comparing((Map.Entry<RequestKey, LongAdder> e) -> e.getKey().tenant()).thenComparing(e -> e.getKey().environment())
                        .thenComparing(e -> e.getKey().operation()).thenComparingInt(e -> e.getKey().status()))
                .forEach(e -> sample(out, CATALOGUE.get(0).name(), List.of("tenant", e.getKey().tenant(), "environment", e.getKey().environment(),
                        "operation", e.getKey().operation(), "status", Integer.toString(e.getKey().status())), e.getValue().sum()));

        header(out, 1);
        requestDurations.entrySet().stream().filter(e -> isServed(served, e.getKey().tenant(), e.getKey().operation()))
                .sorted(Comparator.comparing((Map.Entry<OperationKey, Histogram> e) -> e.getKey().tenant()).thenComparing(e -> e.getKey().environment())
                        .thenComparing(e -> e.getKey().operation()))
                .forEach(e -> histogram(out, CATALOGUE.get(1).name(), List.of("tenant", e.getKey().tenant(), "environment", e.getKey().environment(),
                        "operation", e.getKey().operation()), e.getValue()));

        header(out, 2);
        calls.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<CallKey, LongAdder> e) -> e.getKey().tenant()).thenComparing(e -> e.getKey().environment())
                        .thenComparing(e -> e.getKey().backend()).thenComparing(e -> e.getKey().outcome()))
                .forEach(e -> sample(out, CATALOGUE.get(2).name(), List.of("tenant", e.getKey().tenant(), "environment", e.getKey().environment(),
                        "backend", e.getKey().backend(), "outcome", e.getKey().outcome()), e.getValue().sum()));

        header(out, 3);
        callDurations.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<BackendKey, Histogram> e) -> e.getKey().tenant()).thenComparing(e -> e.getKey().environment())
                        .thenComparing(e -> e.getKey().backend()))
                .forEach(e -> histogram(out, CATALOGUE.get(3).name(), List.of("tenant", e.getKey().tenant(), "environment", e.getKey().environment(),
                        "backend", e.getKey().backend()), e.getValue()));

        header(out, 4);
        sample(out, CATALOGUE.get(4).name(), List.of(), Math.max(0, inFlight.sum()));

        header(out, 5);
        List<PoolGauge> pools = new ArrayList<>(snapshot.pools());
        pools.sort(Comparator.comparing(PoolGauge::tenant).thenComparing(PoolGauge::environment));
        for (PoolGauge pool : pools) {
            sample(out, CATALOGUE.get(5).name(), List.of("tenant", pool.tenant(), "environment", pool.environment(), "state", "in_use"), pool.inUse());
            sample(out, CATALOGUE.get(5).name(), List.of("tenant", pool.tenant(), "environment", pool.environment(), "state", "idle"), pool.idle());
            sample(out, CATALOGUE.get(5).name(), List.of("tenant", pool.tenant(), "environment", pool.environment(), "state", "max"), pool.max());
        }

        header(out, 6);
        for (ReloadOutcome outcome : ReloadOutcome.values()) {
            sample(out, CATALOGUE.get(6).name(), List.of("outcome", outcome.label()), reloads.get(outcome).sum());
        }

        header(out, 7);
        snapshot.served().bundles().stream()
                .sorted(Comparator.comparing(ServedSet.Bundle::tenant).thenComparing(ServedSet.Bundle::name).thenComparing(ServedSet.Bundle::version))
                .forEach(bundle -> sample(out, CATALOGUE.get(7).name(), List.of("tenant", bundle.tenant(), "name", bundle.name(), "version", bundle.version()), 1));

        if (snapshot.certificateNotAfter().isPresent()) {
            header(out, 8);
            sample(out, CATALOGUE.get(8).name(), List.of(), snapshot.certificateNotAfter().get().getEpochSecond());
        }

        header(out, 9);
        sample(out, CATALOGUE.get(9).name(), List.of(), snapshot.ready() ? 1 : 0);

        aboutTheGateway(out, snapshot, served);
        sizes(out, served);
        aboutTheProcess(out);
        return out.toString();
    }

    /** Which gateway runs, since when, when it last reloaded, and what it serves (kickoff gateway 19). */
    private void aboutTheGateway(StringBuilder out, Snapshot snapshot, Set<String> served) {
        header(out, "rpgapi_build_info");
        sample(out, "rpgapi_build_info", List.of("version", build.version(), "revision", build.revision()), 1);

        long startMillis = process.startMillis();
        header(out, "rpgapi_start_time_seconds");
        sample(out, "rpgapi_start_time_seconds", List.of(), seconds(startMillis));

        Map<ReloadOutcome, LastReload> last = new EnumMap<>(ReloadOutcome.class);
        for (ReloadOutcome outcome : ReloadOutcome.values()) {
            LastReload reload = lastReloads.get(outcome).get();
            if (reload != null) {
                last.put(outcome, reload);
            }
        }
        if (!last.isEmpty()) {
            header(out, "rpgapi_last_reload_timestamp_seconds");
            last.forEach((outcome, reload) -> sample(out, "rpgapi_last_reload_timestamp_seconds", List.of("outcome", outcome.label()),
                    seconds(reload.at().toEpochMilli())));
        }

        Map<String, Long> operations = new java.util.TreeMap<>();
        snapshot.served().tenants().keySet().forEach(tenant -> operations.put(tenant, 0L));
        served.forEach(key -> operations.merge(key.substring(0, key.indexOf('\0')), 1L, Long::sum));
        header(out, "rpgapi_operations");
        operations.forEach((tenant, count) -> sample(out, "rpgapi_operations", List.of("tenant", tenant), count));

        if (last.values().stream().anyMatch(reload -> reload.nanos().isPresent())) {
            header(out, "rpgapi_last_reload_duration_seconds");
            last.forEach((outcome, reload) -> reload.nanos().ifPresent(nanos -> sample(out, "rpgapi_last_reload_duration_seconds",
                    List.of("outcome", outcome.label()), nanos / 1e9)));
        }
    }

    /** The sizes of the bodies, with the labels and the requests of the duration. */
    private void sizes(StringBuilder out, Set<String> served) {
        for (String name : List.of("rpgapi_request_size_bytes", "rpgapi_response_size_bytes")) {
            Map<OperationKey, Histogram> series = name.startsWith("rpgapi_request") ? requestSizes : responseSizes;
            header(out, name);
            series.entrySet().stream().filter(e -> isServed(served, e.getKey().tenant(), e.getKey().operation()))
                    .sorted(Comparator.comparing((Map.Entry<OperationKey, Histogram> e) -> e.getKey().tenant()).thenComparing(e -> e.getKey().environment())
                            .thenComparing(e -> e.getKey().operation()))
                    .forEach(e -> histogram(out, name, List.of("tenant", e.getKey().tenant(), "environment", e.getKey().environment(),
                            "operation", e.getKey().operation()), e.getValue()));
        }
    }

    /** The process and the JVM, under the names Prometheus clients for Java use. What the system does not give is left out. */
    private void aboutTheProcess(StringBuilder out) {
        header(out, "process_start_time_seconds");
        sample(out, "process_start_time_seconds", List.of(), seconds(process.startMillis()));
        process.cpuSeconds().ifPresent(cpu -> {
            header(out, "process_cpu_seconds_total");
            sample(out, "process_cpu_seconds_total", List.of(), cpu);
        });
        process.openFds().ifPresent(count -> {
            header(out, "process_open_fds");
            sample(out, "process_open_fds", List.of(), count);
        });
        process.maxFds().ifPresent(count -> {
            header(out, "process_max_fds");
            sample(out, "process_max_fds", List.of(), count);
        });
        List<ProcessInfo.Memory> memory = process.memory();
        header(out, "jvm_memory_used_bytes");
        memory.forEach(area -> sample(out, "jvm_memory_used_bytes", List.of("area", area.area()), area.used()));
        header(out, "jvm_memory_committed_bytes");
        memory.forEach(area -> sample(out, "jvm_memory_committed_bytes", List.of("area", area.area()), area.committed()));
        if (memory.stream().anyMatch(area -> area.max().isPresent())) {
            header(out, "jvm_memory_max_bytes");
            memory.forEach(area -> area.max().ifPresent(max -> sample(out, "jvm_memory_max_bytes", List.of("area", area.area()), max)));
        }
        List<ProcessInfo.Collector> collectors = process.collectors();
        if (!collectors.isEmpty()) {
            header(out, "jvm_gc_collection_seconds");
            for (ProcessInfo.Collector collector : collectors) {
                sample(out, "jvm_gc_collection_seconds_count", List.of("gc", collector.name()), collector.collections());
                sample(out, "jvm_gc_collection_seconds_sum", List.of("gc", collector.name()), collector.seconds());
            }
        }
        header(out, "jvm_threads_current");
        sample(out, "jvm_threads_current", List.of(), process.threads());
        header(out, "jvm_threads_daemon");
        sample(out, "jvm_threads_daemon", List.of(), process.daemonThreads());
    }

    private static double seconds(long epochMillis) {
        return epochMillis / 1000.0;
    }

    private static boolean isServed(Set<String> served, String tenant, String operation) {
        return operation.isEmpty() || served.contains(tenant + "\0" + operation);
    }

    private static void header(StringBuilder out, String name) {
        header(out, CATALOGUE.indexOf(BY_NAME.get(name)));
    }

    private static void header(StringBuilder out, int index) {
        Metric metric = CATALOGUE.get(index);
        out.append("# HELP ").append(metric.name()).append(' ').append(metric.help().replace("\\", "\\\\").replace("\n", "\\n")).append('\n');
        out.append("# TYPE ").append(metric.name()).append(' ').append(metric.type().word()).append('\n');
    }

    private static void histogram(StringBuilder out, String name, List<String> labels, Histogram histogram) {
        long cumulative = 0;
        double[] bounds = histogram.bounds;
        for (int i = 0; i < bounds.length; i++) {
            cumulative += histogram.buckets[i].sum();
            List<String> withLe = new ArrayList<>(labels);
            withLe.add("le");
            withLe.add(number(bounds[i]));
            sample(out, name + "_bucket", withLe, cumulative);
        }
        cumulative += histogram.buckets[bounds.length].sum();
        List<String> inf = new ArrayList<>(labels);
        inf.add("le");
        inf.add("+Inf");
        sample(out, name + "_bucket", inf, cumulative);
        out.append(name).append("_sum");
        labels(out, labels);
        out.append(' ').append(number(histogram.sum.sum())).append('\n');
        // The +Inf bucket of this very pass: _count can never differ from it.
        sample(out, name + "_count", labels, cumulative);
    }

    private static void sample(StringBuilder out, String name, List<String> labels, long value) {
        out.append(name);
        labels(out, labels);
        out.append(' ').append(value).append('\n');
    }

    private static void sample(StringBuilder out, String name, List<String> labels, double value) {
        out.append(name);
        labels(out, labels);
        out.append(' ').append(number(value)).append('\n');
    }

    /** Labels as name and value pairs, the values escaped as the format asks: backslash, double quote and line feed. */
    private static void labels(StringBuilder out, List<String> pairs) {
        if (pairs.isEmpty()) {
            return;
        }
        out.append('{');
        for (int i = 0; i < pairs.size(); i += 2) {
            if (i > 0) {
                out.append(',');
            }
            out.append(pairs.get(i)).append("=\"").append(escape(pairs.get(i + 1))).append('"');
        }
        out.append('}');
    }

    static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    /** A number of the format: an integral value without a fraction, otherwise Java's shortest form. */
    static String number(double value) {
        if (value == Math.rint(value) && !Double.isInfinite(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }
}
