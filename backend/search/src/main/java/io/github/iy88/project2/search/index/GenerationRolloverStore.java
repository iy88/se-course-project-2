package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class GenerationRolloverStore {
    private final JdbcTemplate jdbc;
    private final IndexGenerationStore generations;
    private final RuntimeStateStore runtime;

    private final SemanticEventOutbox semanticEvents;

    public GenerationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations, RuntimeStateStore runtime) {
        this(jdbc, generations, runtime, null);
    }

    public GenerationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations, RuntimeStateStore runtime,
            SemanticEventOutbox semanticEvents) {
        this.jdbc = jdbc;
        this.generations = generations;
        this.runtime = runtime;
        this.semanticEvents = semanticEvents;
    }

    // Register once per deployment process. Running instances must not reassert an older target.
    @Transactional
    public EmbeddingSettings register(EmbeddingSettings configured) {
        IndexGenerationStore.lockRegistration(jdbc);
        var active = generations.ensure(configured);
        var target = target(configured, active);
        jdbc.update("UPDATE search_embedding_generation SET deployment_target = false WHERE deployment_target");
        if (jdbc.update("""
                UPDATE search_embedding_generation SET deployment_target = true
                WHERE generation = ? AND generation_status <> 'RETIRED'
                  AND model_id = ? AND vector_dimensions = ? AND index_name = ?
                """, target.generation(), target.model(), target.dimensions(), target.indexName()) != 1) {
            throw new IllegalStateException("Invalid search deployment target");
        }
        return target;
    }

    private EmbeddingSettings target(EmbeddingSettings config, IndexGeneration active) {
        // The active generation stays the target only while every verified scope follows the current rules.
        if (active.model().equals(config.model()) && active.dimensions() == config.dimensions()
                && !staleProjections()) {
            return settings(config, active.generation());
        }
        var prepared = jdbc.query("""
                SELECT generation FROM search_embedding_generation
                WHERE generation_status = 'PREPARED' AND model_id = ? AND vector_dimensions = ?
                  AND index_name = ? || generation
                ORDER BY deployment_target DESC, created_at DESC LIMIT 1
                """, (row, index) -> row.getString(1), config.model(), config.dimensions(), config.indexPrefix());
        if (!prepared.isEmpty()) {
            return settings(config, prepared.getFirst());
        }
        // Returning to a retired model requires a fresh physical index.
        var fresh = settings(config, config.generation() + "-" + UUID.randomUUID());
        generations.ensure(fresh);
        return fresh;
    }

    /** True while a verified scope still shows documents that other projection rules produced. */
    private boolean staleProjections() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM search_index_attempt a
                    WHERE a.status = 'VERIFIED' AND a.projection_rules IS DISTINCT FROM ?
                      AND NOT EXISTS (SELECT FROM search_scope_retirement r WHERE r.index_scope = a.index_scope))
                """, Boolean.class, IndexDocumentBuilder.RULES_VERSION));
    }

    private static EmbeddingSettings settings(EmbeddingSettings config, String generation) {
        return new EmbeddingSettings(config.provider(), config.model(), config.dimensions(),
                config.callTimeoutMillis(), config.indexPrefix(), generation, config.indexPrefix() + generation);
    }

    @Transactional
    public EmbeddingSettings repair(EmbeddingSettings configured, IndexGeneration source) {
        var replacement = settings(configured, "r" + IndexDocument.digest(source.generation()).substring(0, 32));
        // Acquire the registration lock before UPDATE to avoid upgrading a competing writer's lock.
        IndexGenerationStore.lockRegistration(jdbc);
        if (jdbc.update("""
                UPDATE search_embedding_generation SET deployment_target = false
                WHERE generation = ? AND deployment_target AND generation_status = 'ACTIVE'
                """, source.generation()) == 0) {
            return configured;
        }
        generations.ensure(replacement);
        if (jdbc.update("""
                UPDATE search_embedding_generation SET deployment_target = true
                WHERE generation = ? AND generation_status = 'PREPARED' AND model_id = ?
                  AND vector_dimensions = ? AND index_name = ?
                """, replacement.generation(), source.model(), source.dimensions(), replacement.indexName()) != 1) {
            throw new IllegalStateException("Invalid recovery target");
        }
        return replacement;
    }

    public boolean pending(String generation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM search_embedding_generation
                    WHERE deployment_target AND generation = ? AND generation_status = 'PREPARED')
                """, Boolean.class, generation));
    }

    public List<IndexAttempt> inventory() {
        return jdbc.query("""
                SELECT a.* FROM search_index_attempt a
                WHERE a.status = 'VERIFIED' AND NOT EXISTS (
                    SELECT FROM search_scope_retirement r WHERE r.index_scope = a.index_scope)
                ORDER BY a.kind, a.subject_id, a.candidate_id, a.publication_epoch, a.attempt
                """, IndexExecutionStore::map);
    }

    private boolean ready(String source) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT NOT EXISTS (SELECT FROM search_index_attempt WHERE status = 'RUNNING')
                   AND NOT EXISTS (
                       SELECT FROM search_active_scope s WHERE s.model_generation <> ?
                          OR NOT EXISTS (
                              SELECT FROM search_index_attempt a
                              WHERE a.status = 'VERIFIED' AND a.index_scope = s.index_scope
                                AND a.kind = s.subject_kind AND a.subject_id = s.subject_id
                                AND a.candidate_id = s.candidate_id AND a.publication_epoch = s.publication_epoch
                                AND a.attempt = s.attempt
                                AND NOT EXISTS (SELECT FROM search_scope_retirement r WHERE r.index_scope = a.index_scope)))
                """, Boolean.class, source));
    }

    @Transactional
    public boolean activate(String source, EmbeddingSettings target, List<IndexExecutor.Projected> projections,
            UUID recoveryEpoch) {
        // The locked singleton row prevents a recovery gate change from committing before this switch.
        if (runtime.lockCurrent().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN
                && state.recoveryEpoch().equals(recoveryEpoch)).isEmpty()) {
            return false;
        }
        // Fence claims, receipts and retirements only during the final comparison, never across ES I/O.
        jdbc.execute("""
                LOCK TABLE search_embedding_generation, search_index_attempt, search_scope_retirement,
                    search_active_scope IN EXCLUSIVE MODE NOWAIT
                """);
        if (!pending(target.generation()) || !inventory().equals(attempts(projections)) || !ready(source)) {
            return false;
        }
        if (jdbc.update("""
                UPDATE search_embedding_generation SET generation_status = 'RETIRED',
                    cleanup_after = now() + interval '2 minutes'
                WHERE generation = ? AND generation_status = 'ACTIVE'
                """, source) != 1) {
            return false;
        }
        int moved = jdbc.update("""
                UPDATE search_index_attempt a SET projection_generation = ?, projection_dimensions = ?
                WHERE a.status = 'VERIFIED' AND NOT EXISTS (
                    SELECT FROM search_scope_retirement r WHERE r.index_scope = a.index_scope)
                """, target.generation(), target.dimensions());
        if (moved != projections.size()) {
            throw new IllegalStateException("Verified scope inventory changed");
        }
        for (var projection : projections) {
            adoptDocuments(projection);
        }
        jdbc.update("""
                UPDATE search_active_scope SET model_generation = ?, vector_dimensions = ?, updated_at = now()
                WHERE model_generation = ?
                """, target.generation(), target.dimensions(), source);
        if (jdbc.update("""
                UPDATE search_embedding_generation SET generation_status = 'ACTIVE', activated_at = now()
                WHERE generation = ? AND generation_status = 'PREPARED' AND deployment_target
                """, target.generation()) != 1) {
            throw new IllegalStateException("Search generation changed during activation");
        }
        if (semanticEvents != null) {
            semanticEvents.generationChanged(target.generation(), recoveryEpoch.toString(), Instant.now());
        }
        return true;
    }

    private static List<IndexAttempt> attempts(List<IndexExecutor.Projected> projections) {
        return projections.stream().map(IndexExecutor.Projected::attempt).toList();
    }

    /**
     * Receipts and recovery describe the documents of the current projection. A scope re-projected under
     * other text rules therefore gets the digest and count that were written, while the execution keeps
     * the ones it was verified with.
     */
    private void adoptDocuments(IndexExecutor.Projected projection) {
        IndexAttempt attempt = projection.attempt();
        SearchProjection.Manifest written = projection.manifest();
        boolean changed = !written.chunkDigest().equals(attempt.verificationDigest())
                || written.documentCount() != attempt.expectedDocumentCount();
        jdbc.update("""
                UPDATE search_index_attempt
                SET projection_rules = ?,
                    projection_digest = COALESCE(?, projection_digest),
                    projection_document_count = COALESCE(?, projection_document_count)
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ? AND attempt = ?
                  AND status = 'VERIFIED'
                """, IndexDocumentBuilder.RULES_VERSION, changed ? written.chunkDigest() : null,
                changed ? written.documentCount() : null, attempt.kind().name(), attempt.subjectId(),
                attempt.candidateId(), attempt.publicationEpoch(), attempt.attempt());
    }
}
