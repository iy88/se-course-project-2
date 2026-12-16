package io.github.iy88.project2.search.index;

import io.github.iy88.project2.search.SearchProjection;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

public final class IndexWorker {
    private static final Logger LOG = LoggerFactory.getLogger(IndexWorker.class);
    private static final int MAX_DRAIN_BATCHES = 64;
    private final IndexExecutionStore store;
    private final IndexExecutor executor;
    private final ObjectProvider<SearchProjection> projections;
    private final IndexGenerationStore generations;
    private final IndexWorkScheduler scheduler;
    private final Clock clock;
    private final Object drainLock = new Object();

    public IndexWorker(IndexExecutionStore store, IndexExecutor executor,
            ObjectProvider<SearchProjection> projections, IndexGenerationStore generations) {
        this(store, executor, projections, generations, null, Clock.systemUTC());
    }

    public IndexWorker(IndexExecutionStore store, IndexExecutor executor,
            ObjectProvider<SearchProjection> projections, IndexGenerationStore generations,
            IndexWorkScheduler scheduler, Clock clock) {
        this.store = store;
        this.executor = executor;
        this.projections = projections;
        this.generations = generations;
        this.scheduler = scheduler;
        this.clock = clock;
        if (scheduler != null) {
            scheduler.bind(this::runScheduled);
        }
    }

    /** Low-frequency recovery for startup, lost wakes and failures; normal work is woken on commit. */
    @Scheduled(fixedDelayString = "${SEARCH_INDEX_SCAN_INTERVAL_MS}")
    public void reconcile() {
        wake();
    }

    /** Signals the single tracked scheduler without running index work on the caller thread. */
    public void wake() {
        if (scheduler != null) {
            scheduler.wake();
        }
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
            } catch (RuntimeException failure) {
                LOG.warn("Index worker deferred work ({})", failure.getClass().getSimpleName());
            } finally {
                scheduleNextDue(cutoff, progressed, remaining);
            }
        }
    }

    private DrainResult drain() {
        boolean progressed = false;
        for (int batch = 0; batch < MAX_DRAIN_BATCHES; batch++) {
            boolean batchProgressed = false;
            Optional<IndexExecutionStore.Claim> claim = store.claimDue();
            if (claim.isPresent()) {
                execute(claim.get());
                batchProgressed = true;
            }
            Optional<IndexExecutionStore.Cleanup> cleanup = store.claimCleanup();
            if (cleanup.isPresent()) {
                cleanup(cleanup.get());
                batchProgressed = true;
            }
            if (!batchProgressed) {
                return new DrainResult(progressed, false);
            }
            progressed = true;
        }
        return new DrainResult(progressed, true);
    }

    private void execute(IndexExecutionStore.Claim claim) {
        try {
            executor.execute(claim);
        } catch (RuntimeException failure) {
            LOG.warn("Index worker deferred an attempt ({})", failure.getClass().getSimpleName());
        }
    }

    private void scheduleNextDue(Instant cutoff, boolean progressed, boolean remaining) {
        if (scheduler == null) {
            return;
        }
        try {
            if (remaining) {
                scheduler.wake();
                return;
            }
            Instant now = clock.instant();
            Optional<Instant> next = store.nextDueAt(cutoff);
            if (next.isPresent() && !next.get().isAfter(now)) {
                if (progressed) {
                    scheduler.wake();
                    return;
                }
                next = store.nextDueAt(now);
            }
            next.filter(due -> due.isAfter(now)).ifPresent(scheduler::wakeAt);
        } catch (RuntimeException failure) {
            LOG.warn("Index worker could not schedule the next due attempt ({})",
                    failure.getClass().getSimpleName());
        }
    }

    private void cleanup(IndexExecutionStore.Cleanup cleanup) {
        SearchProjection projection = projections.getIfAvailable();
        if (projection == null) {
            store.finishCleanup(cleanup, false, "INDEX_DEPENDENCY_UNAVAILABLE");
            return;
        }
        if (!store.cleanupStillSafe(cleanup)) {
            store.finishCleanup(cleanup, false, "SCOPE_STILL_ACTIVE");
            return;
        }
        // Scope deletion starts only while the claimed recovery epoch is current; a cleanup that
        // outlived it stays running for the stale-claim recovery.
        if (!store.isCurrentRecovery(cleanup.recoveryEpoch())) {
            return;
        }
        try {
            String generation = cleanup.scope().split(":", 2)[0];
            var indexName = generations.indexName(generation);
            if (indexName.isEmpty()) {
                store.finishCleanup(cleanup, false, "INDEX_GENERATION_NOT_FOUND");
                return;
            }
            var indices = new java.util.LinkedHashSet<>(generations.liveIndices());
            indices.add(indexName.get());
            for (String index : indices) {
                if (projection.exists(index)) {
                    projection.deleteScope(index, cleanup.scope());
                }
            }
            store.finishCleanup(cleanup, true, null);
        } catch (RuntimeException failure) {
            store.finishCleanup(cleanup, false, "INDEX_CLEANUP_FAILED");
        }
    }

    private record DrainResult(boolean progressed, boolean remaining) { }
}
