package io.github.iy88.project2.search.index;

import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import io.github.iy88.project2.search.SearchProjection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

public final class IndexWorker {
    private static final Logger LOG = LoggerFactory.getLogger(IndexWorker.class);
    private static final int MAX_DRAIN_BATCHES = 64;
    private static final int WORK_SLOTS = 2;
    private final IndexExecutionStore store;
    private final IndexExecutor executor;
    private final SearchProjection projections;
    private final IndexGenerationStore generations;
    private final IndexWorkScheduler scheduler;
    private final Clock clock;
    private final GuardedWork work;
    private final Duration retryDelay;
    private final Object drainLock = new Object();

    public IndexWorker(IndexExecutionStore store, IndexExecutor executor,
            SearchProjection projections, IndexGenerationStore generations,
            IndexWorkScheduler scheduler, Clock clock) {
        this(store, executor, projections, generations, scheduler, clock, IndexExecutionStore.STALE_RUNNING_AFTER);
    }

    IndexWorker(IndexExecutionStore store, IndexExecutor executor,
            SearchProjection projections, IndexGenerationStore generations,
            IndexWorkScheduler scheduler, Clock clock, Duration idleTimeout) {
        this.store = Objects.requireNonNull(store, "store");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.projections = Objects.requireNonNull(projections, "projections");
        this.generations = Objects.requireNonNull(generations, "generations");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.work = new GuardedWork(WORK_SLOTS, idleTimeout);
        this.retryDelay = WorkLease.interval(idleTimeout);
        scheduler.bind(this::runScheduled);
    }

    /** Recovery entry for startup, lost wakes and failures; normal work is woken on commit. */
    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        reconcile();
    }

    /** Local recovery hook that only queues a scheduler wake. */
    public void reconcile() {
        wake();
    }

    /** Signals the single tracked scheduler without running index work on the caller thread. */
    public void wake() {
        scheduler.wake();
    }

    /** Synchronous drain retained for acceptance setup and tests. */
    public void runDue() {
        drainAndSchedule();
    }

    private void runScheduled() {
        drainAndSchedule();
    }

    private void drainAndSchedule() {
        synchronized (drainLock) {
            Instant cutoff = clock.instant();
            boolean progressed = false;
            boolean remaining = false;
            try {
                DrainResult result = drain();
                progressed = result.progressed();
                remaining = result.remaining();
            } catch (GuardedWork.Unavailable unavailable) {
                deferGuardedWork(unavailable);
                return;
            } catch (RuntimeException failure) {
                LOG.warn("Index worker deferred work ({})", failure.getClass().getSimpleName());
            }
            scheduleNextDue(cutoff, progressed, remaining);
        }
    }

    private DrainResult drain() {
        boolean progressed = false;
        for (int batch = 0; batch < MAX_DRAIN_BATCHES; batch++) {
            boolean attempted = work.run(this::claimAttempt);
            boolean cleaned = work.run(this::claimCleanup);
            if (!attempted && !cleaned) {
                return new DrainResult(progressed, false);
            }
            progressed = true;
        }
        return new DrainResult(progressed, true);
    }

    private boolean claimAttempt() {
        Optional<IndexExecutionStore.Claim> claim = store.claimDue();
        GuardedWork.checkCurrent();
        claim.ifPresent(this::execute);
        return claim.isPresent();
    }

    private boolean claimCleanup() {
        Optional<IndexExecutionStore.Cleanup> claim = store.claimCleanup();
        GuardedWork.checkCurrent();
        claim.ifPresent(this::cleanup);
        return claim.isPresent();
    }

    private void execute(IndexExecutionStore.Claim claim) {
        try {
            executor.execute(claim);
        } catch (RuntimeException failure) {
            LOG.warn("Index worker deferred an attempt ({})", failure.getClass().getSimpleName());
        }
    }

    private void scheduleNextDue(Instant cutoff, boolean progressed, boolean remaining) {
        try {
            if (remaining) {
                scheduler.wake();
                return;
            }
            Instant now = clock.instant();
            Optional<Instant> next = work.run(() -> store.nextDueAt(cutoff));
            if (next.isPresent() && !next.get().isAfter(now)) {
                if (progressed) {
                    scheduler.wake();
                    return;
                }
                next = work.run(() -> store.nextDueAt(now));
            }
            next.filter(due -> due.isAfter(now)).ifPresent(scheduler::wakeAt);
        } catch (GuardedWork.Unavailable unavailable) {
            deferGuardedWork(unavailable);
        } catch (RuntimeException failure) {
            LOG.warn("Index worker could not schedule the next due attempt ({})",
                    failure.getClass().getSimpleName());
        }
    }

    private void deferGuardedWork(GuardedWork.Unavailable unavailable) {
        if (Thread.currentThread().isInterrupted()) {
            return;
        }
        if (unavailable.started()) {
            LOG.warn("Index work has stalled or lost its lease");
        }
        scheduler.wakeAt(clock.instant().plus(retryDelay));
    }

    private void cleanup(IndexExecutionStore.Cleanup cleanup) {
        try (WorkLease lease = WorkLease.start(WorkLease.interval(IndexExecutionStore.STALE_CLEANUP_AFTER),
                IndexExecutionStore.STALE_CLEANUP_AFTER, () -> store.renewCleanup(cleanup))) {
            try {
                cleanup(cleanup, lease);
            } catch (RuntimeException failure) {
                lease.check();
                store.finishCleanup(cleanup, false, "INDEX_CLEANUP_FAILED");
            }
        }
    }

    private void cleanup(IndexExecutionStore.Cleanup cleanup, WorkLease lease) {
        lease.check();
        boolean safe = store.cleanupStillSafe(cleanup);
        lease.progress();
        if (!safe) {
            store.finishCleanup(cleanup, false, "SCOPE_STILL_ACTIVE");
            return;
        }
        // Scope deletion starts only while the claimed recovery epoch is current; a cleanup that
        // outlived it stays running for the stale-claim recovery.
        if (!store.isCurrentRecovery(cleanup.recoveryEpoch())) {
            return;
        }
        lease.progress();
        String generation = cleanup.scope().split(":", 2)[0];
        var indexName = generations.indexName(generation);
        lease.progress();
        if (indexName.isEmpty()) {
            store.finishCleanup(cleanup, false, "INDEX_GENERATION_NOT_FOUND");
            return;
        }
        var indices = new java.util.LinkedHashSet<>(generations.liveIndices());
        indices.add(indexName.get());
        for (String index : indices) {
            lease.progress();
            if (projections.exists(index)) {
                lease.progress();
                if (!store.renewCleanup(cleanup)) {
                    return;
                }
                lease.progress();
                projections.deleteScope(index, cleanup.scope());
            }
        }
        lease.check();
        store.finishCleanup(cleanup, true, null);
    }

    private record DrainResult(boolean progressed, boolean remaining) { }
}
