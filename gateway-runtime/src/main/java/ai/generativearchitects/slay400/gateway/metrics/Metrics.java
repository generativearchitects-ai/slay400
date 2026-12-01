package ai.generativearchitects.slay400.gateway.metrics;

import ai.generativearchitects.slay400.gateway.pipeline.CompiledOperation;
import ai.generativearchitects.slay400.gateway.pipeline.ServedSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
        COUNTER("counter"), GAUGE("gauge"), HISTOGRAM("histogram");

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

    /** The prefix of every metric: the bundle file type, not the product name (decision 82). */
    public static final String PREFIX = "rpgapi_";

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
            new Metric(PREFIX + "ready", Type.GAUGE, List.of(), "1 while /health/ready answers 200, otherwise 0."));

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
        final LongAdder[] buckets = new LongAdder[BUCKETS.length + 1];
        final DoubleAdder sum = new DoubleAdder();

        Histogram() {
            for (int i = 0; i < buckets.length; i++) {
                buckets[i] = new LongAdder();
            }
        }

        void observe(double seconds) {
            int i = 0;
            while (i < BUCKETS.length && seconds > BUCKETS[i]) {
                i++;
            }
            buckets[i].increment();
            sum.add(seconds);
        }
    }

    private final Map<RequestKey, LongAdder> requests = new ConcurrentHashMap<>();
    private final Map<OperationKey, Histogram> requestDurations = new ConcurrentHashMap<>();
    private final Map<CallKey, LongAdder> calls = new ConcurrentHashMap<>();
    private final Map<BackendKey, Histogram> callDurations = new ConcurrentHashMap<>();
    private final LongAdder inFlight = new LongAdder();
    private final Map<ReloadOutcome, LongAdder> reloads = new EnumMap<>(ReloadOutcome.class);

    /** Empty metrics. */
    public Metrics() {
        for (ReloadOutcome outcome : ReloadOutcome.values()) {
            reloads.put(outcome, new LongAdder());
        }
    }

    /**
     * A request answered by the pipeline. Empty texts for what was not matched.
     *
     * @param nanos how long it took, in nanoseconds
     */
    public void request(String tenant, String environment, String operation, int status, long nanos) {
        requests.computeIfAbsent(new RequestKey(tenant, environment, operation, status), key -> new LongAdder()).increment();
        requestDurations.computeIfAbsent(new OperationKey(tenant, environment, operation), key -> new Histogram()).observe(nanos / 1e9);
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

    /** A reload ended this way. */
    public void reload(ReloadOutcome outcome) {
        reloads.get(outcome).increment();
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
        return out.toString();
    }

    private static boolean isServed(Set<String> served, String tenant, String operation) {
        return operation.isEmpty() || served.contains(tenant + "\0" + operation);
    }

    private static void header(StringBuilder out, int index) {
        Metric metric = CATALOGUE.get(index);
        out.append("# HELP ").append(metric.name()).append(' ').append(metric.help().replace("\\", "\\\\").replace("\n", "\\n")).append('\n');
        out.append("# TYPE ").append(metric.name()).append(' ').append(metric.type().word()).append('\n');
    }

    private static void histogram(StringBuilder out, String name, List<String> labels, Histogram histogram) {
        long cumulative = 0;
        for (int i = 0; i < BUCKETS.length; i++) {
            cumulative += histogram.buckets[i].sum();
            List<String> withLe = new ArrayList<>(labels);
            withLe.add("le");
            withLe.add(number(BUCKETS[i]));
            sample(out, name + "_bucket", withLe, cumulative);
        }
        cumulative += histogram.buckets[BUCKETS.length].sum();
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
