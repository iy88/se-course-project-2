package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

public final class GenerationRollover {
    private final JdbcTemplate jdbc;
    private final GenerationRolloverStore store;
    private final IndexGenerationStore generations;
    private final IndexExecutor executor;
    private final SearchProjection projection;
    private final EmbeddingService embedding;
    private final RuntimeStateStore runtime;
    private EmbeddingSettings target;

    public GenerationRollover(JdbcTemplate jdbc, GenerationRolloverStore store, IndexGenerationStore generations,
            IndexExecutor executor, SearchProjection projection, EmbeddingService embedding,
            RuntimeStateStore runtime) {
        this.jdbc = jdbc;
        this.store = store;
        this.generations = generations;
        this.executor = executor;
        this.projection = projection;
        this.embedding = embedding;
        this.runtime = runtime;
    }

    @Scheduled(fixedDelay = 60_000, scheduler = "generationScheduler")
    public void runDue() {
        // Recovery owns the index while the gate is closed: no target is registered, repaired or built.
        if (!gateOpen()) {
            return;
        }
        if (target == null) {
            target = store.register(embedding.settings());
        }
        if (store.pending(target.generation())) {
            buildWhenLocked(false);
            return;
        }
        var active = generations.active().orElseThrow();
        if (active.model().equals(target.model()) && active.dimensions() == target.dimensions()
                && generations.hasVerifiedScopes() && !projection.exists(active.indexName())) {
            target = store.repair(embedding.settings(), active);
            buildWhenLocked(true);
        }
    }

    // A session lock serializes builders without enclosing model calls in a database transaction.
    private void buildWhenLocked(boolean repair) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var lock = connection.prepareStatement(
                    "SELECT pg_try_advisory_lock(hashtext('search_generation_build'))");
                    var row = lock.executeQuery()) {
                if (row.next() && row.getBoolean(1)) {
                    try {
                        build(repair);
                    } finally {
                        try (var unlock = connection.prepareStatement(
                                "SELECT pg_advisory_unlock(hashtext('search_generation_build'))")) {
                            unlock.execute();
                        }
                    }
                }
            }
            return null;
        });
    }

    private void build(boolean repair) {
        if (!store.pending(target.generation()) || !gateOpen()) {
            return;
        }
        var source = generations.active().orElseThrow();
        var inventory = store.inventory();
        // The candidate index is an external write as well; it starts only while the gate is open.
        if (!gateOpen()) {
            return;
        }
        projection.ensureIndex(target.indexName(), target.dimensions());
        var written = write(inventory, repair);
        if (written == null || !gateOpen()) {
            return;
        }
        for (var projected : written.projections()) {
            verify(projected, written.vector());
        }
        activate(source.generation(), written.projections());
    }

    /** Writes every scope into the target generation; null when the gate closed or the target was replaced. */
    private Written write(List<IndexAttempt> inventory, boolean repair) {
        var candidate = embedding.forSettings(target);
        List<IndexExecutor.Projected> projections = new ArrayList<>(inventory.size());
        float[] vector = new float[0];
        for (var attempt : inventory) {
            // Re-embedding and projection writes stop as soon as the recovery gate closes.
            if (!store.pending(target.generation()) || !gateOpen()) {
                return null;
            }
            // A repair copies snapshot vectors; any other target is embedded again under the current rules.
            var projected = repair ? executor.restore(attempt, candidate) : executor.rebuild(attempt, candidate);
            projections.add(projected);
            vector = repair && vector.length == 0 ? projected.vector() : vector;
        }
        return new Written(projections, repair ? vector : queryVector(candidate));
    }

    private float[] queryVector(EmbeddingService candidate) {
        return candidate.embed(UUID.randomUUID(), UUID.randomUUID(), null, ModelUsagePort.Purpose.SEARCH_QUERY,
                TextEmbeddingModel.TextType.QUERY, List.of("search")).vectors().getFirst();
    }

    private void activate(String source, List<IndexExecutor.Projected> projections) {
        try {
            store.activate(source, target, projections);
        } catch (DataAccessException failure) {
            // A concurrent publication owns a receipt. Retry only after this transaction has rolled back.
            if (!(failure.getMostSpecificCause() instanceof SQLException sql)
                    || !"55P03".equals(sql.getSQLState())) {
                throw failure;
            }
        }
    }

    private record Written(List<IndexExecutor.Projected> projections, float[] vector) { }

    private boolean gateOpen() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN).isPresent();
    }

    /** Re-reads each scope after all writes; the expected documents are the ones this build wrote. */
    private void verify(IndexExecutor.Projected projected, float[] vector) {
        IndexAttempt attempt = projected.attempt();
        SearchProjection.Manifest expected = projected.manifest();
        var manifest = projection.verify(target.indexName(), attempt.indexScope());
        if (manifest.documentCount() != expected.documentCount()
                || manifest.chunkCount() != expected.documentCount()
                || !expected.chunkDigest().equals(manifest.chunkDigest())) {
            throw new IllegalStateException("Candidate search manifest changed");
        }
        if (manifest.documentCount() > 0) {
            var query = new SearchProjection.Query(
                    Set.of("COURSE_METADATA", "COURSE_OUTLINE", "SECTION_BODY", "MATERIAL"),
                    List.of(attempt.indexScope()), target.generation(), "search", vector, 1, 10);
            if (projection.knn(target.indexName(), query).isEmpty()) {
                throw new IllegalStateException("Candidate vector search returned no matching document");
            }
        }
    }
}
