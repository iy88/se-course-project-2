package io.github.iy88.project2.core.async.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** One local heartbeat per claimed operation. Ownership checks must also fence the durable commit. */
public final class WorkLease implements AutoCloseable {
    private static final ScopedValue<WorkLease> CURRENT = ScopedValue.newInstance();

    /** Bind only for the synchronous operation that owns this lease. */
    public <T> T during(Supplier<T> work) {
        check();
        return ScopedValue.where(CURRENT, this).call(work::get);
    }

    public static void checkCurrent() {
        if (CURRENT.isBound()) {
            CURRENT.get().check();
        }
    }

    public static void progressCurrent() {
        if (CURRENT.isBound()) {
            CURRENT.get().progress();
        }
    }

    private final CountDownLatch stopped = new CountDownLatch(1);
    private final GuardedWork.Watch watch = GuardedWork.current();
    private final long idleNanos;
    private volatile long progressAt = System.nanoTime();
    private volatile RuntimeException failure;

    private WorkLease(Duration interval, Duration idle, BooleanSupplier renew) {
        Objects.requireNonNull(renew);
        long delay = positiveNanos(interval);
        idleNanos = idle == null ? Long.MAX_VALUE : positiveNanos(idle);
        Thread.ofVirtual().name("work-lease").start(() -> {
            if (watch == null) {
                run(delay, renew);
            } else {
                GuardedWork.withWatch(watch, () -> run(delay, renew));
            }
        });
    }

    public static Duration interval(Duration leaseDuration) {
        return Duration.ofNanos(Math.min(TimeUnit.SECONDS.toNanos(15),
                Math.max(1, positiveNanos(leaseDuration) / 3)));
    }

    private static long positiveNanos(Duration duration) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("Lease durations must be positive");
        }
        return duration.toNanos();
    }

    public static WorkLease start(Duration interval, BooleanSupplier renew) {
        return new WorkLease(interval, null, renew);
    }

    public static WorkLease start(Duration interval, Duration noProgressTimeout, BooleanSupplier renew) {
        return new WorkLease(interval, Objects.requireNonNull(noProgressTimeout), renew);
    }

    private void run(long delay, BooleanSupplier renew) {
        try {
            while (!stopped.await(delay, TimeUnit.NANOSECONDS)) {
                if (!heartbeat(renew)) {
                    return;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            close();
        }
    }

    private synchronized boolean heartbeat(BooleanSupplier renew) {
        if (stopped.getCount() == 0) {
            return false;
        }
        try {
            if (active() && renew.getAsBoolean()) {
                return true;
            }
        } catch (RuntimeException unavailable) {
            failure = unavailable;
        }
        if (watch != null) {
            watch.lose();
        }
        close();
        return false;
    }

    private boolean active() {
        return (watch == null || watch.active()) && System.nanoTime() - progressAt < idleNanos;
    }

    /** Only real application progress may reset the idle window. */
    public void progress() {
        check();
        if (watch != null) {
            watch.advance();
        }
        progressAt = System.nanoTime();
    }

    public void check() {
        if (stopped.getCount() == 0 || !active()) {
            throw new IllegalStateException("Work lease lost or stalled", failure);
        }
    }

    /** Wait for an in-flight renewal before allowing the owner to release its resources. */
    @Override
    public synchronized void close() {
        stopped.countDown();
    }
}
