package io.github.iy88.project2.search.index;

import io.github.iy88.project2.search.SearchProjection;
import java.util.Optional;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

public final class IndexWorker {
    private final IndexExecutionStore store;
    private final IndexExecutor executor;
    private final ObjectProvider<SearchProjection> projections;
    private final IndexGenerationStore generations;

    public IndexWorker(IndexExecutionStore store, IndexExecutor executor,
            ObjectProvider<SearchProjection> projections, IndexGenerationStore generations) {
        this.store = store;
        this.executor = executor;
        this.projections = projections;
        this.generations = generations;
    }

    @Scheduled(fixedDelayString = "${SEARCH_INDEX_SCAN_INTERVAL_MS}")
    public void runDue() {
        for (int count = 0; count < 8; count++) {
            Optional<IndexExecutionStore.Claim> claim = store.claimDue();
            if (claim.isEmpty()) {
                break;
            }
            try {
                executor.execute(claim.get());
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(IndexWorker.class).warn("Index worker deferred an attempt ({})",
                        failure.getClass().getSimpleName());
            }
        }
        for (int count = 0; count < 8; count++) {
            Optional<IndexExecutionStore.Cleanup> cleanup = store.claimCleanup();
            if (cleanup.isEmpty()) {
                break;
            }
            cleanup(cleanup.get());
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
}
