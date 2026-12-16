package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.util.Optional;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

class ElasticsearchGenerationCleanupIT {
    private static final String PREFIX = "rag-chunks-ggeneration-it-";
    private static final String OLD_INDEX = PREFIX + "old";

    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;

    private final ElasticsearchRest elasticsearch = mock(ElasticsearchRest.class);

    @BeforeAll
    static void migrateIsolatedDatabase() {
        String url = System.getenv("I02_GENERATION_CLEANUP_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/issue81_generation_it"),
                "Use an isolated loopback issue81_generation_it database");
        source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_GENERATION_CLEANUP_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_GENERATION_CLEANUP_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
    }

    @BeforeEach
    void seedModelGenerations() {
        jdbc.execute("TRUNCATE public.search_active_scope, public.search_index_attempt, public.search_embedding_generation");
        saveGeneration("old", "PREPARED", true);
        saveGeneration("current", "ACTIVE", true);
        saveGeneration("ready", "PREPARED", false);
    }

    @Test
    void onlyRetiredGenerationsReachElasticsearch() throws Exception {
        var cleanup = new ElasticsearchGenerationCleanup(source, elasticsearch, PREFIX);
        assertThat(cleanup.clearRetired()).isZero();
        org.mockito.Mockito.verifyNoInteractions(elasticsearch);
    }

    @Test
    void anActiveScopePreventsDeletingTheRetiredIndex() {
        jdbc.update("UPDATE public.search_embedding_generation SET generation_status = 'RETIRED' "
                + "WHERE generation = 'old'");
        jdbc.update("""
                INSERT INTO public.search_active_scope
                  (subject_kind, subject_id, candidate_id, publication_epoch, attempt, model_generation,
                   vector_dimensions, index_scope)
                VALUES ('COURSE', gen_random_uuid(), gen_random_uuid(), 1, 1, 'old', 3, 'test-old-scope')
                """);
        var cleanup = new ElasticsearchGenerationCleanup(source, elasticsearch, PREFIX);
        assertThatThrownBy(cleanup::clearRetired).hasMessageContaining("active scope");
        verify(elasticsearch, org.mockito.Mockito.never()).find(any(Request.class));
    }

    @Test
    void scheduledSweepRetriesAndRecordsCompletion() throws Exception {
        jdbc.update("UPDATE public.search_embedding_generation SET generation_status = 'RETIRED' "
                + "WHERE generation = 'old'");
        var cleanup = new ElasticsearchGenerationCleanup(source, elasticsearch, PREFIX);
        when(elasticsearch.find(any(Request.class))).thenThrow(new IllegalStateException("unavailable"))
                .thenAnswer(call -> {
                    Request request = call.getArgument(0);
                    assertThat(request.getEndpoint()).isEqualTo("/" + OLD_INDEX);
                    return Optional.empty();
                });
        assertThatThrownBy(() -> cleanup.clearRetired()).hasMessage("unavailable");
        assertThat(cleanup.clearRetired()).isEqualTo(1);
        assertThat(cleanup.clearRetired()).isZero();
        assertThat(status("current")).isEqualTo("ACTIVE");
        assertThat(status("ready")).isEqualTo("PREPARED");
        assertThatThrownBy(() -> jdbc.update("UPDATE public.search_embedding_generation "
                + "SET generation_status = 'PREPARED' WHERE generation = 'old'"))
                .hasMessageContaining("cannot be reused");
    }

    private static void saveGeneration(String generation, String status, boolean activated) {
        jdbc.update("""
                INSERT INTO public.search_embedding_generation
                  (generation, model_id, vector_dimensions, index_name, generation_status, activated_at)
                VALUES (?, 'test-model', 3, ?, ?, CASE WHEN ? THEN now() END)
                """, generation, PREFIX + generation, status, activated);
    }

    private static String status(String generation) {
        return jdbc.queryForObject("""
                SELECT generation_status FROM public.search_embedding_generation WHERE generation = ?
                """, String.class, generation);
    }
}
