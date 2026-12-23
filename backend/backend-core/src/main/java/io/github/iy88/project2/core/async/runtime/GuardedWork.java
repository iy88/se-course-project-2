package io.github.iy88.project2.core.async.runtime;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** The caller can abandon a stalled operation even if the operation ignores interruption. */
public final class GuardedWork {
    private static final ScopedValue<Watch> CURRENT = ScopedValue.newInstance();
    private final Semaphore slots;
    private final long idleNanos;

    public GuardedWork(int maxConcurrent, Duration idle) {
        idleNanos = idle.toNanos();
        if (maxConcurrent < 1 || idleNanos <= 0) {
            throw new IllegalArgumentException("Positive concurrency and idle timeout required");
        }
        slots = new Semaphore(maxConcurrent);
    }

    public static void checkCurrent() {
        Watch watch = current();
        if (watch != null && !watch.active()) {
            throw new Unavailable(true);
        }
    }

    static void withWatch(Watch watch, Runnable action) {
        ScopedValue.where(CURRENT, watch).run(action);
    }

    static Watch current() {
        return CURRENT.isBound() ? CURRENT.get() : null;
    }

    public <T> T run(Supplier<T> work) {
        if (!slots.tryAcquire()) {
            throw new Unavailable(false);
        }
        Watch watch = new Watch(idleNanos);
        CompletableFuture<T> result = new CompletableFuture<>();
        Thread thread = Thread.ofVirtual().name("guarded-work").start(() -> {
            try {
                T value = ScopedValue.where(CURRENT, watch).call(() -> {
                    checkCurrent();
                    return work.get();
                });
                result.complete(value);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            } finally {
                // An abandoned task keeps its slot until it actually exits.
                slots.release();
                watch.finished.complete(null);
            }
        });
        try {
            watch.await();
            return result.join();
        } catch (java.util.concurrent.CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw failure;
        } finally {
            if (!result.isDone()) {
                watch.lose();
                thread.interrupt();
            }
        }
    }

    static final class Watch {
        private final CompletableFuture<Void> finished = new CompletableFuture<>();
        private final long idle;
        private volatile long last = System.nanoTime();
        private volatile boolean lost;

        Watch(long idle) {
            this.idle = idle;
        }

        boolean active() {
            return !lost && System.nanoTime() - last < idle;
        }

        void advance() {
            if (!active()) {
                lose();
                throw new Unavailable(true);
            }
            last = System.nanoTime();
        }

        void lose() {
            lost = true;
            finished.complete(null);
        }

        void await() {
            while (active()) {
                try {
                    finished.get(Math.max(1, idle - (System.nanoTime() - last)), TimeUnit.NANOSECONDS);
                    if (active()) {
                        return;
                    }
                } catch (TimeoutException elapsed) {
                    continue; // Progress during the wait moves the next check.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException failure) {
                    throw new IllegalStateException(failure);
                }
            }
            lose();
            throw new Unavailable(true);
        }
    }

    public static final class Unavailable extends IllegalStateException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final boolean started;

        private Unavailable(boolean started) {
            super(started ? "Execution lost ownership or stalled" : "Execution capacity exhausted");
            this.started = started;
        }

        public boolean started() {
            return started;
        }
    }
}
