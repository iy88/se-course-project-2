package io.github.iy88.project2.search.index;

import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class GenerationRolloverStore {
    private final JdbcTemplate jdbc;
    private final IndexGenerationStore generations;

    public GenerationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations) {
        this.jdbc = jdbc;
        this.generations = generations;
    }

    // Register once per deployment process. Running instances must not reassert an older target.
    @Transactional
    public EmbeddingSettings register(EmbeddingSettings configured) {
        jdbc.execute("LOCK TABLE search_embedding_generation IN SHARE ROW EXCLUSIVE MODE");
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
        if (active.model().equals(config.model()) && active.dimensions() == config.dimensions()) {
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

    private static EmbeddingSettings settings(EmbeddingSettings config, String generation) {
        return new EmbeddingSettings(config.provider(), config.model(), config.dimensions(),
                config.callTimeoutMillis(), config.indexPrefix(), generation, config.indexPrefix() + generation);
    }

    @Transactional
    public EmbeddingSettings repair(EmbeddingSettings configured, IndexGeneration source) {
        var replacement = settings(configured, "r" + IndexDocument.digest(source.generation()).substring(0, 32));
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
    public boolean activate(String source, EmbeddingSettings target, List<IndexAttempt> verified) {
        // Fence claims, receipts and retirements only during the final comparison, never across ES I/O.
        jdbc.execute("""
                LOCK TABLE search_embedding_generation, search_index_attempt, search_scope_retirement,
                    search_active_scope IN EXCLUSIVE MODE NOWAIT
                """);
        if (!pending(target.generation()) || !inventory().equals(verified)
                || !ready(source)) {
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
        if (moved != verified.size()) {
            throw new IllegalStateException("Verified scope inventory changed");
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
        return true;
    }
}
