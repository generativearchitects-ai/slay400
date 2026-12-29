package ai.generativearchitects.slay400.gateway.metrics;

import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * What the process and the JVM say about themselves when {@code /metrics} is read (kickoff gateway 19). A value the system does
 * not give is empty or left out of a list, never 0 or -1. The real reader is {@link JvmProcess}; a test gives another.
 */
public interface ProcessInfo {

    /** One area of the memory of the JVM. */
    record Memory(String area, long used, long committed, OptionalLong max) {
    }

    /** One garbage collector: collections so far and the seconds they took. */
    record Collector(String name, long collections, double seconds) {
    }

    /** When the process started, in milliseconds since 1970-01-01T00:00:00Z. */
    long startMillis();

    /** The CPU time the process used, in seconds. */
    OptionalDouble cpuSeconds();

    /** The file descriptors open now; only where the system gives them. */
    OptionalLong openFds();

    /** The most file descriptors the process may open; only where the system gives it. */
    OptionalLong maxFds();

    /** The memory of the JVM by area, {@code heap} then {@code nonheap}. */
    List<Memory> memory();

    /** The garbage collectors the JVM runs, by name. */
    List<Collector> collectors();

    /** The platform threads now. */
    int threads();

    /** Of them, the daemon threads. */
    int daemonThreads();
}
