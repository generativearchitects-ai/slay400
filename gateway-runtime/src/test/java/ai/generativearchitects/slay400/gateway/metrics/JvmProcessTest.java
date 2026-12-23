package ai.generativearchitects.slay400.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import javax.management.ObjectName;
import org.junit.jupiter.api.Test;

/** What {@link JvmProcess} makes of what the JVM says: a negative number is "not given" and is never passed on. */
class JvmProcessTest {

    private static GarbageCollectorMXBean collector(String name, long collections, long millis) {
        return new GarbageCollectorMXBean() {
            @Override
            public long getCollectionCount() {
                return collections;
            }

            @Override
            public long getCollectionTime() {
                return millis;
            }

            @Override
            public String getName() {
                return name;
            }

            @Override
            public boolean isValid() {
                return true;
            }

            @Override
            public String[] getMemoryPoolNames() {
                return new String[0];
            }

            @Override
            public ObjectName getObjectName() {
                return null;
            }
        };
    }

    @Test
    void theCpuTimeIsInSecondsAndANegativeOneIsNotGiven() {
        assertThat(JvmProcess.cpuSeconds(-1)).isEmpty();
        assertThat(JvmProcess.cpuSeconds(0)).hasValue(0.0);
        assertThat(JvmProcess.cpuSeconds(1_500_000_000L)).hasValue(1.5);
    }

    @Test
    void aNegativeCountOrSizeIsNotGivenAndZeroIs() {
        assertThat(JvmProcess.given(-1)).isEmpty();
        assertThat(JvmProcess.given(0)).hasValue(0);
        assertThat(JvmProcess.given(1_048_576)).hasValue(1_048_576);
    }

    @Test
    void aMemoryAreaWithoutALimitHasNoMaxAndOneWithALimitHasIt() {
        ProcessInfo.Memory unlimited = JvmProcess.memory("nonheap", new MemoryUsage(0, 10, 20, -1));
        assertThat(unlimited).isEqualTo(new ProcessInfo.Memory("nonheap", 10, 20, java.util.OptionalLong.empty()));
        ProcessInfo.Memory limited = JvmProcess.memory("heap", new MemoryUsage(0, 10, 20, 400));
        assertThat(limited).isEqualTo(new ProcessInfo.Memory("heap", 10, 20, java.util.OptionalLong.of(400)));
        assertThat(JvmProcess.memory("heap", new MemoryUsage(0, 0, 0, 0)).max()).hasValue(0);
    }

    @Test
    void theCollectorsAreByNameAndOneThatDoesNotGiveItsCountOrItsTimeIsLeftOut() {
        List<ProcessInfo.Collector> found = JvmProcess.collectors(List.of(collector("Zeta", 3, 1500), collector("Alpha", 0, 0),
                collector("NoCount", -1, 10), collector("NoTime", 5, -1), collector("Mid", 1, 1)));
        assertThat(found).containsExactly(new ProcessInfo.Collector("Alpha", 0, 0.0), new ProcessInfo.Collector("Mid", 1, 0.001),
                new ProcessInfo.Collector("Zeta", 3, 1.5));
    }

    @Test
    void theThreadsAreCountedAndTheDaemonOnesAreAmongThem() throws Exception {
        CountDownLatch stop = new CountDownLatch(1);
        Thread daemon = new Thread(() -> {
            try {
                stop.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        daemon.setDaemon(true);
        daemon.start();
        try {
            JvmProcess jvm = new JvmProcess();
            assertThat(jvm.daemonThreads()).isPositive();
            assertThat(jvm.threads()).isGreaterThanOrEqualTo(jvm.daemonThreads());
        } finally {
            stop.countDown();
            daemon.join();
        }
    }
}
