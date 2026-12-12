package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class IndexExecutionStoreIT {
    private static AnnotationConfigApplicationContext context;
    private static MutableClock clock;

    @BeforeAll
    static void start() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"),
                "Use an isolated loopback issue81_scope_it database");
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(required("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv().getOrDefault("I02_PG_TEST_PASSWORD", ""));
        Flyway.configure().dataSource(source).load().migrate();
        clock = new MutableClock(Instant.parse("2026-12-11T01:00:00Z"));
        context = new AnnotationConfigApplicationContext();
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(source));
        context.registerBean(PlatformTransactionManager.class,
                () -> new DataSourceTransactionManager(source));
        context.register(TestConfiguration.class);
        context.refresh();
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void cleanTables() {
        context.getBean(JdbcTemplate.class).execute("""
                TRUNCATE search_index_attempt, search_index_retry, search_active_scope,
                         search_index_cleanup, search_scope_retirement, search_vector_snapshot,
                         search_embedding_generation
                """);
    }

    @Test
    void advancesAttemptsOnlyAfterTheBackoffAndKeepsLateResultsOut() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var intent = new PublicationPort.Intent(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, contentId, 1, "sha256:input"), null, null, null);
        store.register(intent);
        var attemptOne = store.claimDue().orElseThrow();
        assertThat(attemptOne.attempt()).isEqualTo(1);
        assertThat(attemptOne.status()).isEqualTo("RUNNING");

        store.markRetryable(attemptOne, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
        assertThat(store.claimDue()).isEmpty();
        clock.advance(Duration.ofSeconds(5));
        var attemptTwo = store.claimDue().orElseThrow();
        assertThat(attemptTwo.attempt()).isEqualTo(2);

        var verification = new PublicationPort.Verification("gtest", 3, "scope-one", 2, 2, "sha256:digest");
        assertThat(store.markVerified(attemptTwo, verification, 2)).isTrue();
        var receipt = store.lockCurrentReceipt(attemptTwo.key()).orElseThrow();
        assertThat(receipt.outcome()).isEqualTo(PublicationPort.Outcome.VERIFIED);
        assertThat(receipt.verification().indexScope()).isEqualTo("scope-one");
        assertThat(receipt.verification().expectedDocumentCount()).isEqualTo(2);
        assertThat(store.markVerified(attemptOne, verification, 2)).isFalse();
        assertThat(store.activeScopeDetails(PublicationPort.Kind.COURSE, List.of(courseId)))
                .containsEntry(courseId, new IndexExecutionStore.ActiveScope(contentId, 1, 2, "gtest", 3,
                        "scope-one"));
    }

    @Test
    void retriesAreIdempotentAndCleanupChecksTheActiveScope() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                "sha256:retry");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var first = store.claimDue().orElseThrow();
        store.markExhausted(first, "INDEX_DEPENDENCY_UNAVAILABLE");
        var retried = store.requestRetry(candidate, "retry-key");
        assertThat(retried.attempt()).isEqualTo(2);
        assertThat(store.requestRetry(candidate, "retry-key")).isEqualTo(retried);
        var second = store.claimDue().orElseThrow();
        assertThat(second.attempt()).isEqualTo(2);
        var verification = new PublicationPort.Verification("gtest", 3, "scope-retry", 1, 1, "sha256:retry");
        assertThat(store.markVerified(second, verification, 1)).isTrue();

        store.enqueueCleanup(second, "scope-retry");
        var activeCleanup = store.claimCleanup().orElseThrow();
        assertThat(store.cleanupStillSafe(activeCleanup)).isFalse();
        store.finishCleanup(activeCleanup, false, "SCOPE_STILL_ACTIVE");

        store.enqueueCleanup(first, "scope-old");
        var oldCleanup = store.claimCleanup().orElseThrow();
        assertThat(store.cleanupStillSafe(oldCleanup)).isTrue();
        store.finishCleanup(oldCleanup, true, null);
    }

    @Test
    void recallUsesTheCurrentPublishedCandidateRatherThanTheNewestVerifiedPointer() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID firstContent = UUID.randomUUID();
        UUID secondContent = UUID.randomUUID();
        var first = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, firstContent, 1,
                "sha256:first");
        var second = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, secondContent, 2,
                "sha256:second");
        store.register(new PublicationPort.Intent(first, null, null, null));
        var firstAttempt = store.claimDue().orElseThrow();
        assertThat(store.markVerified(firstAttempt,
                new PublicationPort.Verification("gtest", 3, "scope-first", 1, 1, "sha256:first"),
                1)).isTrue();
        store.register(new PublicationPort.Intent(second, null, null, null));
        var secondAttempt = store.claimDue().orElseThrow();
        assertThat(store.markVerified(secondAttempt,
                new PublicationPort.Verification("gtest", 3, "scope-second", 1, 1, "sha256:second"),
                1)).isTrue();

        Map<UUID, ActiveScopeReader.ExpectedScope> firstExpected = Map.of(courseId,
                new ActiveScopeReader.ExpectedScope(firstContent, 1));
        Map<UUID, ActiveScopeReader.ExpectedScope> secondExpected = Map.of(courseId,
                new ActiveScopeReader.ExpectedScope(secondContent, 2));
        assertThat(store.verifiedScopes(PublicationPort.Kind.COURSE, firstExpected))
                .containsEntry(courseId, new IndexExecutionStore.ActiveScope(firstContent, 1, 1, "gtest", 3,
                        "scope-first"));
        assertThat(store.verifiedScopes(PublicationPort.Kind.COURSE, secondExpected))
                .containsEntry(courseId, new IndexExecutionStore.ActiveScope(secondContent, 2, 1, "gtest", 3,
                        "scope-second"));
    }

    @Test
    void aTrustedRetirementReleasesAnOldActiveScopeAndRejectsAnotherIdentity() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                "sha256:retired");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var attempt = store.claimDue().orElseThrow();
        assertThat(store.markVerified(attempt,
                new PublicationPort.Verification("gtest", 3, "scope-retired", 1, 1, "sha256:retired"),
                1)).isTrue();

        store.retire(new PublicationPort.RetiredScope(candidate, "scope-retired"));
        var cleanup = store.claimCleanup().orElseThrow();
        assertThat(store.cleanupStillSafe(cleanup)).isTrue();
        store.finishCleanup(cleanup, true, null);

        var other = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, UUID.randomUUID(), 1,
                "sha256:other");
        assertThatThrownBy(() -> store.retire(new PublicationPort.RetiredScope(other, "scope-retired")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.retire(new PublicationPort.RetiredScope(candidate, "missing-scope")))
                .isInstanceOf(IllegalArgumentException.class);
        store.retire(new PublicationPort.RetiredScope(candidate, "scope-retired"));
        assertThat(store.claimCleanup()).isEmpty();
        assertThatThrownBy(() -> store.requestRetry(candidate, "retired-retry"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aLateReceiptCannotApplyAfterANewerAttemptExists() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                "sha256:late");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var first = store.claimDue().orElseThrow();
        assertThat(store.markVerified(first,
                new PublicationPort.Verification("gtest", 3, "scope-late", 1, 1, "sha256:late"),
                1)).isTrue();
        var retry = store.requestRetry(candidate, "late-retry");
        assertThat(retry.attempt()).isEqualTo(2);
        assertThat(store.lockCurrentReceipt(first.key())).isEmpty();
        assertThat(store.lockCurrentReceipt(retry)).isEmpty();
        var second = store.claimDue().orElseThrow();
        assertThat(store.markVerified(second,
                new PublicationPort.Verification("gtest", 3, "scope-late-two", 1, 1, "sha256:late"),
                1)).isTrue();
        assertThat(store.lockCurrentReceipt(second.key())).get()
                .extracting(receipt -> receipt.verification().indexScope()).isEqualTo("scope-late-two");
    }

    @Test
    void aStaleRunningAttemptIsReclaimedThroughANewAttempt() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                "sha256:stale");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var first = store.claimDue().orElseThrow();
        clock.advance(Duration.ofMinutes(16));
        var second = store.claimDue().orElseThrow();
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.status()).isEqualTo("RUNNING");
        assertThat(store.markVerified(first,
                new PublicationPort.Verification("gtest", 3, "scope-stale", 1, 1, "sha256:stale"),
                1)).isFalse();
    }

    @Test
    void cleanupIsClaimedOnceAndRecoversAfterAWorkerStops() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 1,
                "sha256:cleanup");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var attempt = store.claimDue().orElseThrow();
        store.markExhausted(attempt, "INDEX_DEPENDENCY_UNAVAILABLE");
        store.enqueueCleanup(attempt, "scope-cleanup");

        var firstWorker = store.claimCleanup().orElseThrow();
        assertThat(firstWorker.cleanupAttempt()).isEqualTo(2);
        assertThat(store.claimCleanup()).isEmpty();
        clock.advance(Duration.ofMinutes(16));
        var recoveredWorker = store.claimCleanup().orElseThrow();
        assertThat(recoveredWorker.scope()).isEqualTo("scope-cleanup");
        assertThat(recoveredWorker.cleanupAttempt()).isEqualTo(3);
        store.finishCleanup(firstWorker, true, null);
        assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                "SELECT status FROM search_index_cleanup WHERE index_scope = ?",
                String.class, "scope-cleanup")).isEqualTo("RUNNING");
        store.finishCleanup(recoveredWorker, true, null);
        assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                "SELECT status FROM search_index_cleanup WHERE index_scope = ?",
                String.class, "scope-cleanup")).isEqualTo("DONE");
    }

    @Test
    void aModelGenerationChangeDoesNotSilentlyReplaceTheActiveGeneration() {
        var generations = context.getBean(IndexGenerationStore.class);
        var first = generations.ensure(new io.github.iy88.project2.search.embedding.EmbeddingSettings(
                "dashscope", "model", 3, 1000, "rag-chunks-gtest-", "gen-one",
                "rag-chunks-gtest-gen-one"));
        assertThat(first.status()).isEqualTo("ACTIVE");
        var candidate = generations.ensure(new io.github.iy88.project2.search.embedding.EmbeddingSettings(
                "dashscope", "model", 3, 1000, "rag-chunks-gtest-", "gen-two",
                "rag-chunks-gtest-gen-two"));
        assertThat(candidate.generation()).isEqualTo("gen-one");
        assertThat(generations.active()).get().extracting(IndexGeneration::generation).isEqualTo("gen-one");
    }

    @Test
    void rejectsAnActiveGenerationOutsideTheConfiguredIndexPrefix() {
        context.getBean(JdbcTemplate.class).update("""
                INSERT INTO search_embedding_generation
                (generation, model_id, vector_dimensions, index_name, generation_status, activated_at)
                VALUES ('gother', 'model', 3, 'rag-chunks-gprod-gother', 'ACTIVE', now())
                """);

        assertThatThrownBy(() -> context.getBean(IndexGenerationStore.class).ensure(
                new io.github.iy88.project2.search.embedding.EmbeddingSettings(
                        "dashscope", "model", 3, 1000, "rag-chunks-gdev-", "gtest",
                        "rag-chunks-gdev-gtest")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside the configured index prefix");
    }

    @Test
    void storesValidatedVectorsAndRejectsAChangedInput() {
        var store = context.getBean(IndexExecutionStore.class);
        var snapshots = context.getBean(SnapshotStore.class);
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, materialId, versionId, 1,
                "sha256:snapshot");
        store.register(new PublicationPort.Intent(candidate, null, 1L, "sha256:file"));
        var attempt = store.claimDue().orElseThrow();
        var input = new SnapshotStore.SnapshotInput("chunk-1", "正文", "标题", Map.of("source", "MATERIAL"));
        snapshots.save(attempt, "gtest", "model", 3, List.of(input), List.of(new float[] {1, 2, 3}));
        var found = snapshots.find(attempt, "gtest", "sha256:snapshot", List.of(input));
        assertThat(found).isPresent();
        assertThat(found.get().getFirst()).containsExactly(1f, 2f, 3f);
        assertThat(snapshots.find(attempt, "gtest", "sha256:other", List.of(input))).isEmpty();
    }

    @Test
    void localElasticsearchSwitchesFrom1024To768Dimensions() throws Exception {
        String url = System.getenv("SEARCH_ROLLOVER_TEST_URL");
        assumeTrue(url != null && url.matches("http://127[.]0[.]0[.]1:[0-9]+"));
        var endpoint = java.net.URI.create(url);
        String user = System.getenv().getOrDefault("SK07_ES_TEST_USERNAME", "test");
        String password = System.getenv().getOrDefault("SK07_ES_TEST_PASSWORD", "test");
        try (var rest = new io.github.iy88.project2.search.ElasticsearchRest(endpoint, user, password, 10000);
                var projection = new io.github.iy88.project2.search.ElasticsearchProjection(
                        endpoint, user, password, 10000)) {
            var info = rest.send(new co.elastic.clients.transport.rest5_client.low_level.Request("GET", "/"));
            assertThat(info.path("cluster_name").asString()).isEqualTo("search-rollover-local");
            new GenerationScenario(context, projection).realDimensionChange(rest);
        }
    }

    @Test
    void failedSnapshotRestorationRetriesWithoutCallingTheProvider() {
        new GenerationScenario(context).recoverMissingIndex();
    }

    @Test
    void dimensionChangeKeepsServingUntilVerifiedAndCommitted() throws Exception {
        new GenerationScenario(context).dimensionChange();
    }

    @Test
    void modelChangeRechecksInventoryAndNeverReusesRetiredIndex() {
        new GenerationScenario(context).modelChange();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TestConfiguration {
        @Bean
        Clock clock() {
            return clock;
        }

        @Bean
        IndexExecutionStore indexExecutionStore(JdbcTemplate jdbc, Clock clock) {
            return new IndexExecutionStore(jdbc, clock);
        }

        @Bean
        IndexGenerationStore indexGenerationStore(JdbcTemplate jdbc) {
            return new IndexGenerationStore(jdbc);
        }

        @Bean
        GenerationRolloverStore generationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations) {
            return new GenerationRolloverStore(jdbc, generations);
        }

        @Bean
        SnapshotStore snapshotStore(JdbcTemplate jdbc) {
            return new SnapshotStore(jdbc);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
