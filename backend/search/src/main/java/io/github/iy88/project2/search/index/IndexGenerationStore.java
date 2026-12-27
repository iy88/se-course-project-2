package io.github.iy88.project2.search.index;

import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public class IndexGenerationStore implements GenerationReader {
    private final JdbcTemplate jdbc;

    public IndexGenerationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<IndexGeneration> active() {
        return jdbc.query("""
                SELECT generation, model_id, vector_dimensions, index_name, generation_status
                FROM search_embedding_generation WHERE generation_status = 'ACTIVE'
                """, (row, index) -> new IndexGeneration(row.getString("generation"),
                row.getString("model_id"), row.getInt("vector_dimensions"), row.getString("index_name"),
                row.getString("generation_status"))).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public java.util.Optional<String> indexName(String generation) {
        return jdbc.query("SELECT index_name FROM search_embedding_generation WHERE generation = ?",
                (row, index) -> row.getString("index_name"), generation).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public List<String> liveIndices() {
        return jdbc.query("""
                SELECT index_name FROM search_embedding_generation WHERE generation_status <> 'RETIRED'
                """, (row, index) -> row.getString(1));
    }

    public boolean hasVerifiedScopes() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM search_index_attempt a WHERE a.status = 'VERIFIED'
                    AND NOT EXISTS (SELECT FROM search_scope_retirement r WHERE r.index_scope = a.index_scope))
                """, Boolean.class));
    }

    static void lockRegistration(JdbcTemplate jdbc) {
        // No row exists to lock on first use. Serialize before touching either unique index.
        jdbc.execute("LOCK TABLE search_embedding_generation IN SHARE ROW EXCLUSIVE MODE");
    }

    /** First use activates the configured generation. Later configurations can only prepare a replacement. */
    @Transactional
    public IndexGeneration ensure(EmbeddingSettings settings) {
        var current = active();
        if (current.isPresent() && current.get().generation().equals(settings.generation())) {
            return requirePrefix(current.get(), settings);
        }
        lockRegistration(jdbc);
        jdbc.update("""
                INSERT INTO search_embedding_generation
                (generation, model_id, vector_dimensions, index_name, generation_status)
                VALUES (?, ?, ?, ?, 'PREPARED')
                ON CONFLICT (generation) DO NOTHING
                """, settings.generation(), settings.model(), settings.dimensions(), settings.indexName());
        // Another worker may have activated its generation while this transaction waited.
        var registered = active();
        if (registered.isPresent()) {
            return requirePrefix(registered.get(), settings);
        }
        int activated = jdbc.update("""
                UPDATE search_embedding_generation
                SET generation_status = 'ACTIVE', activated_at = now()
                WHERE generation = ? AND generation_status = 'PREPARED'
                """, settings.generation());
        if (activated != 1) {
            throw new IllegalStateException("The configured Elasticsearch generation cannot be activated");
        }
        return new IndexGeneration(settings.generation(), settings.model(), settings.dimensions(),
                settings.indexName(), "ACTIVE");
    }

    private static IndexGeneration requirePrefix(IndexGeneration active, EmbeddingSettings settings) {
        if (!active.indexName().startsWith(settings.indexPrefix())) {
            throw new IllegalStateException("Active Elasticsearch generation is outside the configured index prefix");
        }
        return active;
    }
}
