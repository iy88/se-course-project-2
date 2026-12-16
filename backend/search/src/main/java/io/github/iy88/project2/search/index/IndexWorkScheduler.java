package io.github.iy88.project2.search.index;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single tracked worker scheduler. Immediate and delayed wakes coalesce into one pending wake at
 * the earliest requested instant, and one daemon thread drains work without overlapping runs.
 */
public final class IndexWorkScheduler implements IndexWakeSignal, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(IndexWorkScheduler.class);
    private final Clock clock;
    private final Object lock = new Object();
    private Runnable task;
    private Thread thread;
    private Instant wakeAt;
    private boolean closed;

    public IndexWorkScheduler(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    void bind(Runnable task) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (this.task != null) {
                throw new IllegalStateException("An index worker scheduler task is already bound");
            }
            this.task = Objects.requireNonNull(task);
            if (wakeAt != null) {
                startThreadLocked();
                lock.notifyAll();
            }
        }
    }

    @Override
    public void wake() {
        request(clock.instant());
    }

    @Override
    public void wakeAt(Instant dueAt) {
        if (dueAt == null) {
            return;
        }
        request(dueAt);
    }

    private void request(Instant at) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (wakeAt == null || at.isBefore(wakeAt)) {
                wakeAt = at;
            }
            if (task != null) {
                startThreadLocked();
            }
            lock.notifyAll();
        }
    }

    private void startThreadLocked() {
        if (thread != null) {
            return;
        }
        thread = Thread.ofPlatform().daemon(true).name("search-index-worker").start(this::loop);
    }

    private void loop() {
        while (true) {
            Runnable current;
            synchronized (lock) {
                while (!closed && (wakeAt == null || task == null)) {
                    if (!awaitLock()) {
                        return;
                    }
                }
                if (closed) {
                    return;
                }
                Instant due = wakeAt;
                Instant now = clock.instant();
                if (due.isAfter(now)) {
                    if (awaitUntil(due)) {
                        return;
                    }
                    continue;
                }
                wakeAt = null;
                current = task;
            }
            try {
                current.run();
            } catch (RuntimeException failure) {
                LOG.warn("Index worker run failed ({})", failure.getClass().getSimpleName());
            }
        }
    }

    /** Waits while holding the lock; returns false when interrupted and stopping. */
    private boolean awaitLock() {
        try {
            lock.wait();
            return true;
        } catch (InterruptedException interrupted) {
            return !closed;
        }
    }

    /** Waits until the requested instant; returns false when the wake should be re-evaluated. */
    private boolean awaitUntil(Instant due) {
        long nanos;
        try {
            nanos = Duration.between(clock.instant(), due).toNanos();
        } catch (ArithmeticException overflow) {
            nanos = Long.MAX_VALUE / 2;
        }
        if (nanos <= 0) {
            return false;
        }
        try {
            lock.wait(nanos / 1_000_000L, (int) (nanos % 1_000_000L));
        } catch (InterruptedException interrupted) {
            return closed;
        }
        return false;
    }

    @Override
    public void close() {
        Thread toJoin;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            lock.notifyAll();
            toJoin = thread;
            thread = null;
        }
        if (toJoin != null && toJoin != Thread.currentThread()) {
            toJoin.interrupt();
            try {
                toJoin.join(1_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
