package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Delivers one publisher's owned outbox routes from committed notifications and due timers.
 * A committed outbox notification only coalesces a wake-up; publication and database guards stay
 * in the single timer thread or an exclusive recovery call, never on the producer's request thread.
 */
public final class OutboxPublishLauncher implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(OutboxPublishLauncher.class.getName());
    private static final long MAX_TIMER_DELAY_MILLIS = Duration.ofDays(365).toMillis();

    private final OutboxStore outbox;
    private final OutboxPublisher publisher;
    private final RuntimeStateStore runtime;
    private final OutboxOwnership ownership;
    private final Clock clock;
    private final List<OutboxRoute> routes;
    private final int batchSize;
    private final ScheduledThreadPoolExecutor executor;
    private final ReentrantLock publishLock = new ReentrantLock();
    private final Object stateLock = new Object();
    private final AtomicLong signals = new AtomicLong();
    private ScheduledFuture<?> timer;
    private Instant timerDue;
    private boolean started;
    private volatile boolean closed;
    private volatile boolean ownershipLost;

    public OutboxPublishLauncher(OutboxStore outbox, OutboxPublisher publisher, RuntimeStateStore runtime,
            Clock clock, List<OutboxRoute> routes, int batchSize) {
        this(outbox, publisher, runtime, clock, routes, batchSize, OutboxOwnership.unrestricted());
    }

    public OutboxPublishLauncher(OutboxStore outbox, OutboxPublisher publisher, RuntimeStateStore runtime,
            Clock clock, List<OutboxRoute> routes, int batchSize, OutboxOwnership ownership) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.ownership = Objects.requireNonNull(ownership, "ownership");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (routes == null || routes.isEmpty() || routes.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Owned outbox routes are required");
        }
        if (new HashSet<>(routes).size() != routes.size()) {
            throw new IllegalArgumentException("Owned outbox routes must be unique");
        }
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Outbox batch size must be between 1 and 1000");
        }
        this.routes = List.copyOf(routes);
        this.batchSize = batchSize;
        this.executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "outbox-publish-timer");
            thread.setDaemon(true);
            return thread;
        });
        this.executor.setRemoveOnCancelPolicy(true);
        this.executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    }

    /** Starts the timer and schedules the boot recovery scan. */
    public void start() {
        synchronized (stateLock) {
            if (started || closed) {
                return;
            }
            started = true;
            arm(clock.instant());
        }
    }

    /** Signals that a committed outbox change happened; coalesces into the single timer. */
    public void signalChanged() {
        if (closed || ownershipLost) {
            return;
        }
        signals.incrementAndGet();
        synchronized (stateLock) {
            if (!started || closed || ownershipLost) {
                return;
            }
            arm(clock.instant());
        }
    }

    /** Scheduled recovery and boot catch-up path; serialized with the timer by the publish lock. */
    public void recoverNow() {
        if (closed || ownershipLost) {
            return;
        }
        runCycle();
    }

    private void timerFired() {
        synchronized (stateLock) {
            timer = null;
            timerDue = null;
            if (closed || !started || ownershipLost) {
                return;
            }
        }
        runCycle();
    }

    private void runCycle() {
        publishLock.lock();
        try {
            if (closed || ownershipLost) {
                return;
            }
            ownership.requireOwned();
            long observed = signals.get();
            AsyncRuntimeState state = runtime.current()
                    .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
            if (state.gateState() != AsyncRuntimeState.GateState.OPEN) {
                finishCycle(null, observed);
                return;
            }
            UUID epoch = state.recoveryEpoch();
            Instant now = clock.instant();
            Optional<Instant> earliest = earliestPending(epoch);
            if (earliest.isPresent() && earliest.get().isAfter(now)) {
                finishCycle(earliest.get(), observed);
                return;
            }
            boolean failed = false;
            if (earliest.isPresent()) {
                for (OutboxRoute route : routes) {
                    try {
                        ownership.requireOwned();
                        publisher.publishDue(epoch, route, batchSize, now);
                    } catch (OutboxOwnership.OwnershipLostException lost) {
                        throw lost;
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        finishCycle(null, observed);
                        return;
                    } catch (RuntimeException failure) {
                        failed = true;
                        LOGGER.log(Level.WARNING, "Outbox publish batch failed", failure);
                    }
                }
            }
            Instant after = clock.instant();
            ownership.requireOwned();
            Optional<Instant> next = earliestPending(epoch);
            if (failed) {
                Instant retry = after.plusSeconds(1);
                finishCycle(next.filter(nextDue -> nextDue.isBefore(retry)).orElse(retry), observed);
            } else {
                finishCycle(next.orElse(null), observed);
            }
        } catch (OutboxOwnership.OwnershipLostException lost) {
            markOwnershipLost();
        } catch (RuntimeException failure) {
            LOGGER.log(Level.WARNING, "Outbox publish cycle failed", failure);
            finishCycle(clock.instant().plusSeconds(1), signals.get());
        } finally {
            publishLock.unlock();
        }
    }

    private Optional<Instant> earliestPending(UUID epoch) {
        Instant earliest = null;
        for (OutboxRoute route : routes) {
            ownership.requireOwned();
            Optional<Instant> candidate = outbox.nextPendingAt(epoch, route);
            if (candidate.isPresent() && (earliest == null || candidate.get().isBefore(earliest))) {
                earliest = candidate.get();
            }
        }
        return Optional.ofNullable(earliest);
    }

    private void finishCycle(Instant nextDue, long observed) {
        synchronized (stateLock) {
            if (!started || closed || ownershipLost) {
                return;
            }
            if (signals.get() != observed) {
                arm(clock.instant());
                return;
            }
            if (nextDue == null) {
                cancelTimer();
                return;
            }
            arm(nextDue);
        }
    }

    private void arm(Instant due) {
        if (!started || closed || ownershipLost) {
            return;
        }
        if (timer != null && !timer.isDone()) {
            if (timerDue != null && !due.isBefore(timerDue)) {
                return;
            }
            timer.cancel(false);
        }
        timerDue = due;
        long delay = delayMillis(clock.instant(), due);
        try {
            timer = executor.schedule(this::timerFired, delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException rejected) {
            timer = null;
            timerDue = null;
        }
    }

    private void cancelTimer() {
        if (timer != null) {
            timer.cancel(false);
            timer = null;
            timerDue = null;
        }
    }

    private void markOwnershipLost() {
        ownershipLost = true;
        synchronized (stateLock) {
            cancelTimer();
        }
        LOGGER.warning("Outbox publisher lost database ownership; stopping publication");
    }

    private static long delayMillis(Instant now, Instant due) {
        if (!due.isAfter(now)) {
            return 0L;
        }
        try {
            long millis = Duration.between(now, due).toMillis();
            return Math.min(Math.max(millis, 0L), MAX_TIMER_DELAY_MILLIS);
        } catch (ArithmeticException overflow) {
            return MAX_TIMER_DELAY_MILLIS;
        }
    }

    @Override
    public void close() {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            closed = true;
            started = false;
            cancelTimer();
        }
        publishLock.lock();
        publishLock.unlock();
        executor.shutdownNow();
        try {
            executor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
