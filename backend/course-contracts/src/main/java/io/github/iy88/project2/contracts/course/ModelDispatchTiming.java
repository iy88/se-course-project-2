package io.github.iy88.project2.contracts.course;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Per-process bounded observations. The only labels are purpose, dispatch outcome and stage. */
public final class ModelDispatchTiming {
    public enum Stage { WINDOW, GRANT_RECEIPT, AUTHORIZATION, INITIAL_VERIFY, TRACE, EVIDENCE, FINAL_VERIFY, CONFIRM, OUTBOUND_VERIFY, REMAINING, TOTAL }
    public enum Outcome { CONFIRMED, EXPIRED, REJECTED }

    private static final Map<String, Window> OBSERVATIONS = new ConcurrentHashMap<>();
    private final long start = System.nanoTime();
    private final ModelUsagePort.Purpose purpose;
    private final EnumMap<Stage, Long> micros = new EnumMap<>(Stage.class);
    private boolean finished;

    public ModelDispatchTiming(ModelUsagePort.Purpose purpose, Instant grantedAt, Instant receivedAt) {
        this.purpose = purpose;
        // Redis timestamps have millisecond precision. Local segments use a monotonic clock.
        long receipt = Math.max(0L, Duration.between(grantedAt, receivedAt).toMillis());
        micros.put(Stage.GRANT_RECEIPT, receipt * 1000L);
    }

    public void window(Instant grantedAt, Instant sendBefore) {
        Duration length = Duration.between(grantedAt, sendBefore);
        if (!length.isNegative() && length.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0) {
            micros.put(Stage.WINDOW, length.toNanos() / 1000L);
        }
    }

    public <T> T measure(Stage stage, Supplier<T> work) {
        long before = System.nanoTime();
        try {
            return work.get();
        } finally {
            micros.put(stage, (System.nanoTime() - before) / 1000L);
        }
    }

    public void recheck(Runnable check) {
        measure(Stage.EVIDENCE, () -> {
            check.run();
            return null;
        });
    }

    /** Called after the confirmation transaction returns and Redis revalidates the permit. */
    public boolean confirmBefore(Instant now, Instant deadline) {
        if (!now.isBefore(deadline)) {
            return false;
        }
        micros.put(Stage.REMAINING, Duration.between(now, deadline).toNanos() / 1000L);
        finish(Outcome.CONFIRMED);
        return true;
    }

    public synchronized void finish(Outcome outcome) {
        if (finished) {
            return;
        }
        finished = true;
        micros.put(Stage.TOTAL, micros.get(Stage.GRANT_RECEIPT) + (System.nanoTime() - start) / 1000L);
        String prefix = purpose.name() + "." + outcome.name() + ".";
        micros.forEach((key, value) -> OBSERVATIONS.computeIfAbsent(prefix + key.name(),
                ignored -> new Window()).add(value));
    }

    /** Samples are in microseconds. A larger lifetime count makes any truncation explicit. */
    public record Distribution(long count, long[] samples, long p50, long p95, long p99, long max) { }

    public static Map<String, Distribution> snapshot() {
        var snapshot = new TreeMap<String, Distribution>();
        OBSERVATIONS.forEach((key, window) -> snapshot.put(key, window.snapshot()));
        return snapshot;
    }

    private static final class Window {
        private final long[] values = new long[4096];
        private long count;

        synchronized void add(long value) {
            values[(int) (count % values.length)] = value;
            count++;
        }

        synchronized Distribution snapshot() {
            long[] copy = Arrays.copyOf(values, (int) Math.min(count, values.length));
            Arrays.sort(copy);
            return new Distribution(count, copy, percentile(copy, 50), percentile(copy, 95),
                    percentile(copy, 99), percentile(copy, 100));
        }

        private static long percentile(long[] sorted, int percent) {
            return sorted.length == 0 ? 0 : sorted[(sorted.length * percent + 99) / 100 - 1];
        }
    }
}
