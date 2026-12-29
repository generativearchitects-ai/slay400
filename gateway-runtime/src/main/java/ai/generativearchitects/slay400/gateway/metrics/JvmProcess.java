package ai.generativearchitects.slay400.gateway.metrics;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * {@link ProcessInfo} read from the management interfaces of the JVM itself ({@code java.lang.management}, and the two methods of
 * {@code com.sun.management} that this JDK has for the CPU time and the file descriptors): no library, no file, no command, no
 * system property and no environment variable is read. What a system does not give is empty: the file descriptors on Windows,
 * the limit of a memory area that has none.
 */
public final class JvmProcess implements ProcessInfo {

    @Override
    public long startMillis() {
        return ManagementFactory.getRuntimeMXBean().getStartTime();
    }

    @Override
    public OptionalDouble cpuSeconds() {
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
                return cpuSeconds(os.getProcessCpuTime());
            }
        } catch (RuntimeException | LinkageError e) {
            // The interface is not there or says no: the value is left out.
        }
        return OptionalDouble.empty();
    }

    @Override
    public OptionalLong openFds() {
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.UnixOperatingSystemMXBean os) {
                return given(os.getOpenFileDescriptorCount());
            }
        } catch (RuntimeException | LinkageError e) {
            // Not a system that has file descriptors: the value is left out.
        }
        return OptionalLong.empty();
    }

    @Override
    public OptionalLong maxFds() {
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.UnixOperatingSystemMXBean os) {
                return given(os.getMaxFileDescriptorCount());
            }
        } catch (RuntimeException | LinkageError e) {
            // Not a system that has file descriptors: the value is left out.
        }
        return OptionalLong.empty();
    }

    @Override
    public List<Memory> memory() {
        return List.of(memory("heap", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage()),
                memory("nonheap", ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage()));
    }

    /** The CPU time the JVM reports in nanoseconds, in seconds; empty where it reports a negative number, which means it cannot say. */
    static OptionalDouble cpuSeconds(long nanos) {
        return nanos < 0 ? OptionalDouble.empty() : OptionalDouble.of(nanos / 1e9);
    }

    /** A count or a size the JVM reports; empty where it reports a negative number (-1), which means it does not give it. */
    static OptionalLong given(long value) {
        return value < 0 ? OptionalLong.empty() : OptionalLong.of(value);
    }

    static Memory memory(String area, MemoryUsage usage) {
        return new Memory(area, usage.getUsed(), usage.getCommitted(), given(usage.getMax()));
    }

    @Override
    public List<Collector> collectors() {
        return collectors(ManagementFactory.getGarbageCollectorMXBeans());
    }

    /** The collectors that give both their count and their time, by name; one that gives either as a negative number is left out. */
    static List<Collector> collectors(List<? extends GarbageCollectorMXBean> beans) {
        List<Collector> found = new ArrayList<>();
        for (GarbageCollectorMXBean bean : beans) {
            long count = bean.getCollectionCount();
            long millis = bean.getCollectionTime();
            if (count >= 0 && millis >= 0) {
                found.add(new Collector(bean.getName(), count, millis / 1000.0));
            }
        }
        found.sort(Comparator.comparing(Collector::name));
        return found;
    }

    @Override
    public int threads() {
        return ManagementFactory.getThreadMXBean().getThreadCount();
    }

    @Override
    public int daemonThreads() {
        return ManagementFactory.getThreadMXBean().getDaemonThreadCount();
    }
}
