package io.github.iy88.project2.search.index;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.ElasticsearchIndexNames;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;

/** Removes the Elasticsearch projection of a committed, retired generation. */
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public final class ElasticsearchGenerationCleanup implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ElasticsearchGenerationCleanup.class);
    private final DataSource database;
    private final ElasticsearchRest elasticsearch;
    private final String prefix;

    public ElasticsearchGenerationCleanup(DataSource database, ElasticsearchRest elasticsearch, String prefix) {
        this.database = database;
        this.elasticsearch = elasticsearch;
        this.prefix = ElasticsearchIndexNames.requirePrefix(prefix);
    }

    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        try {
            runDue();
        } catch (SQLException | RuntimeException failure) {
            LOG.warn("Search generation cleanup deferred ({})", failure.getClass().getSimpleName());
        }
    }

    public void runDue() throws SQLException {
        clearRetired();
    }

    int clearRetired() throws SQLException {
        int count = 0;
        RuntimeException firstFailure = null;
        for (String generation : pendingGenerations()) {
            try {
                if (clearRetiredGeneration(generation)) {
                    count++;
                }
            } catch (RuntimeException failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
        return count;
    }

    private List<String> pendingGenerations() throws SQLException {
        var generations = new ArrayList<String>();
        try (var connection = database.getConnection();
                var query = connection.prepareStatement("""
                        SELECT generation FROM public.search_embedding_generation
                        WHERE generation_status = 'RETIRED' AND index_deleted_at IS NULL
                          AND (cleanup_after IS NULL OR cleanup_after <= now())
                        ORDER BY activated_at, generation
                        """);
                var rows = query.executeQuery()) {
            while (rows.next()) {
                generations.add(rows.getString(1));
            }
        }
        return generations;
    }

    private boolean clearRetiredGeneration(String generation) throws SQLException {
        String index = ElasticsearchIndexNames.forGeneration(prefix, generation);
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                if (!claimRetired(connection, generation)) {
                    return false;
                }
                verifyCandidate(connection, generation, index);
                deleteIndex(index);
                try (var update = connection.prepareStatement("""
                        UPDATE public.search_embedding_generation SET index_deleted_at = now()
                        WHERE generation = ? AND generation_status = 'RETIRED'
                        """)) {
                    update.setString(1, generation);
                    update.executeUpdate();
                }
                connection.commit();
                return true;
            } finally {
                connection.rollback();
            }
        }
    }

    private static boolean claimRetired(Connection connection, String generation) throws SQLException {
        try (var select = connection.prepareStatement("""
                SELECT generation FROM public.search_embedding_generation
                WHERE generation = ? AND generation_status = 'RETIRED' AND index_deleted_at IS NULL
                FOR UPDATE SKIP LOCKED
                """)) {
            select.setString(1, generation);
            try (var row = select.executeQuery()) {
                return row.next();
            }
        }
    }

    private void deleteIndex(String exact) {
        var delete = new Request("DELETE", "/" + exact);
        delete.addParameter("expand_wildcards", "none");
        var result = elasticsearch.find(delete);
        if (result.isPresent() && !result.orElseThrow().path("acknowledged").asBoolean(false)) {
            throw new IllegalStateException("Elasticsearch generation deletion was not acknowledged");
        }
        if (elasticsearch.find(new Request("GET", "/" + exact)).isPresent()) {
            throw new IllegalStateException("Elasticsearch generation index still exists");
        }
    }

    private void verifyCandidate(Connection connection, String generation, String index) throws SQLException {
        try (var select = connection.prepareStatement("""
                SELECT old.index_name,
                       old.activated_at IS NOT NULL AND old.generation_status = 'RETIRED' AS retired,
                       active.generation AS successor, active.index_name AS successor_index,
                       EXISTS (SELECT FROM public.search_active_scope scope
                               WHERE scope.model_generation = old.generation) AS active_scope,
                       EXISTS (SELECT FROM public.search_index_attempt attempt
                               WHERE attempt.status = 'RUNNING'
                                 AND (attempt.model_generation IS NULL
                                      OR attempt.model_generation = old.generation)) AS running
                FROM public.search_embedding_generation old
                LEFT JOIN public.search_embedding_generation active ON active.generation_status = 'ACTIVE'
                WHERE old.generation = ?
                """)) {
            select.setString(1, generation);
            try (var row = select.executeQuery()) {
                if (!row.next() || !index.equals(row.getString("index_name")) || !row.getBoolean("retired")) {
                    throw new IllegalStateException("Only an exact, previously active and superseded index may be removed");
                }
                String successor = row.getString("successor");
                if (successor == null || !ElasticsearchIndexNames.forGeneration(prefix, successor)
                        .equals(row.getString("successor_index"))) {
                    throw new IllegalStateException("An active generation in the configured namespace is required");
                }
                if (row.getBoolean("active_scope") || row.getBoolean("running")) {
                    throw new IllegalStateException("The generation still has an active scope or an unresolved index attempt");
                }
            }
        }
    }

    @Override
    public void close() throws IOException {
        elasticsearch.close();
    }
}
