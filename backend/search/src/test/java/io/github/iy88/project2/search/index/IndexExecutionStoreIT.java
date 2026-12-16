package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.course.PublicationPort.Candidate;
import io.github.iy88.project2.contracts.course.PublicationPort.ExecutionKey;
import io.github.iy88.project2.contracts.course.PublicationPort.Verification;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

class IndexExecutionStoreIT {
    private static AnnotationConfigApplicationContext context;
    private static MutableClock clock;
    private static MutableRuntime runtime;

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
        runtime = new MutableRuntime();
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
        context.getBean(JdbcTemplate.class).update(
                "UPDATE public.search_index_revision SET revision = 0 WHERE singleton");
        runtime.reset();
    }

    @Test
    void advancesAttemptsOnlyAfterTheBackoffAndKeepsLateResultsOut() {
        var store = context.getBean(IndexExecutionStore.class);
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        var intent = new PublicationPort.Intent(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, contentId, 1, "sha256:input"), null, null, null);
        store.register(intent);
        var claimOne = store.claimDue().orElseThrow();
        assertThat(claimOne.recoveryEpoch()).isEqualTo(runtime.epoch());
        var attemptOne = claimOne.attempt();
        assertThat(attemptOne.attempt()).isEqualTo(1);
        assertThat(attemptOne.status()).isEqualTo("RUNNING");

        store.markRetryable(claimOne, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
        assertThat(store.claimDue()).isEmpty();
        clock.advance(Duration.ofSeconds(5));
        var claimTwo = store.claimDue().orElseThrow();
        var attemptTwo = claimTwo.attempt();
        assertThat(attemptTwo.attempt()).isEqualTo(2);

        var verification = new PublicationPort.Verification("gtest", 3, "scope-one", 2, 2, "sha256:digest");
        assertThat(store.markVerified(claimTwo, verification, 2)).isTrue();
        var receipt = store.lockCurrentReceipt(attemptTwo.key()).orElseThrow();
        assertThat(receipt.outcome()).isEqualTo(PublicationPort.Outcome.VERIFIED);
        assertThat(receipt.verification().indexScope()).isEqualTo("scope-one");
        assertThat(receipt.verification().expectedDocumentCount()).isEqualTo(2);
        assertThat(store.markVerified(claimOne, verification, 2)).isFalse();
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
        assertThat(second.attempt().attempt()).isEqualTo(2);
        var verification = new PublicationPort.Verification("gtest", 3, "scope-retry", 1, 1, "sha256:retry");
        assertThat(store.markVerified(second, verification, 1)).isTrue();

        store.enqueueCleanup(second.attempt(), "scope-retry");
        var activeCleanup = store.claimCleanup().orElseThrow();
        assertThat(store.cleanupStillSafe(activeCleanup)).isFalse();
        store.finishCleanup(activeCleanup, false, "SCOPE_STILL_ACTIVE");

        store.enqueueCleanup(first.attempt(), "scope-old");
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
        var firstClaim = store.claimDue().orElseThrow();
        assertThat(store.markVerified(firstClaim,
                new PublicationPort.Verification("gtest", 3, "scope-first", 1, 1, "sha256:first"),
                1)).isTrue();
        store.register(new PublicationPort.Intent(second, null, null, null));
        var secondClaim = store.claimDue().orElseThrow();
        assertThat(store.markVerified(secondClaim,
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
        var claim = store.claimDue().orElseThrow();
        assertThat(store.markVerified(claim,
                new PublicationPort.Verification("gtest", 3, "scope-retired", 1, 1, "sha256:retired"),
                1)).isTrue();
        var key = claim.attempt().key();
        assertThat(store.lockCurrentReceipt(key)).isPresent();

        store.retire(new PublicationPort.RetiredScope(candidate, "scope-retired"));
        assertThat(store.lockCurrentReceipt(key)).isEmpty();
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
    void aDuplicateRetirementDoesNotReopenFailedCleanupOrRefreshARunningLease() {
        var store = context.getBean(IndexExecutionStore.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        var failedCandidate = verified(store, "sha256:retire-failed", "scope-retire-failed");
        store.retire(new PublicationPort.RetiredScope(failedCandidate, "scope-retire-failed"));
        var failedCleanup = store.claimCleanup().orElseThrow();
        store.finishCleanup(failedCleanup, false, "INDEX_CLEANUP_FAILED");
        Instant failedNext = cleanupNextAttemptAt(jdbc, "scope-retire-failed");
        Instant failedUpdated = cleanupUpdatedAt(jdbc, "scope-retire-failed");

        clock.advance(Duration.ofSeconds(5));
        store.retire(new PublicationPort.RetiredScope(failedCandidate, "scope-retire-failed"));

        assertThat(cleanupStatus("scope-retire-failed")).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject(
                "SELECT failure_code FROM search_index_cleanup WHERE index_scope = ?",
                String.class, "scope-retire-failed")).isEqualTo("INDEX_CLEANUP_FAILED");
        assertThat(cleanupNextAttemptAt(jdbc, "scope-retire-failed")).isEqualTo(failedNext);
        assertThat(cleanupUpdatedAt(jdbc, "scope-retire-failed")).isEqualTo(failedUpdated);
        assertThat(store.claimCleanup()).isEmpty();
        clock.advance(Duration.ofSeconds(25));
        var failedRetry = store.claimCleanup().orElseThrow();
        assertThat(failedRetry.scope()).isEqualTo("scope-retire-failed");
        store.finishCleanup(failedRetry, true, null);

        var runningCandidate = verified(store, "sha256:retire-running", "scope-retire-running");
        store.retire(new PublicationPort.RetiredScope(runningCandidate, "scope-retire-running"));
        var running = store.claimCleanup().orElseThrow();
        assertThat(running.scope()).isEqualTo("scope-retire-running");
        Instant runningUpdated = cleanupUpdatedAt(jdbc, "scope-retire-running");

        clock.advance(Duration.ofMinutes(14));
        store.retire(new PublicationPort.RetiredScope(runningCandidate, "scope-retire-running"));

        assertThat(cleanupStatus("scope-retire-running")).isEqualTo("RUNNING");
        assertThat(cleanupUpdatedAt(jdbc, "scope-retire-running")).isEqualTo(runningUpdated);
        assertThat(store.claimCleanup()).isEmpty();
        clock.advance(Duration.ofMinutes(2));
        var recovered = store.claimCleanup().orElseThrow();
        assertThat(recovered.scope()).isEqualTo("scope-retire-running");
        assertThat(recovered.cleanupAttempt()).isEqualTo(3);
        store.finishCleanup(recovered, true, null);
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
        assertThat(store.lockCurrentReceipt(first.attempt().key())).isEmpty();
        assertThat(store.lockCurrentReceipt(retry)).isEmpty();
        var second = store.claimDue().orElseThrow();
        assertThat(store.markVerified(second,
                new PublicationPort.Verification("gtest", 3, "scope-late-two", 1, 1, "sha256:late"),
                1)).isTrue();
        assertThat(store.lockCurrentReceipt(second.attempt().key())).get()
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
        assertThat(second.attempt().attempt()).isEqualTo(2);
        assertThat(second.attempt().status()).isEqualTo("RUNNING");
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
        var claim = store.claimDue().orElseThrow();
        store.markExhausted(claim, "INDEX_DEPENDENCY_UNAVAILABLE");
        store.enqueueCleanup(claim.attempt(), "scope-cleanup");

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
    void nextDueAtTracksAttemptBackoffStaleRecoveryAndCleanupRetry() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:next-due");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        assertThat(store.nextDueAt(clock.instant())).isEmpty();
        var claim = store.claimDue().orElseThrow();
        assertThat(store.nextDueAt(clock.instant())).contains(clock.instant().plus(Duration.ofMinutes(15)));

        store.markRetryable(claim, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
        assertThat(store.nextDueAt(clock.instant())).contains(clock.instant().plus(Duration.ofSeconds(5)));
        clock.advance(Duration.ofSeconds(5));
        var second = store.claimDue().orElseThrow();
        store.markExhausted(second, "INDEX_DEPENDENCY_UNAVAILABLE");
        assertThat(store.nextDueAt(clock.instant())).isEmpty();

        store.enqueueCleanup(second.attempt(), "scope-next-due");
        assertThat(store.nextDueAt(clock.instant())).isEmpty();
        var cleanup = store.claimCleanup().orElseThrow();
        assertThat(store.nextDueAt(clock.instant())).contains(clock.instant().plus(Duration.ofMinutes(15)));
        store.finishCleanup(cleanup, false, "INDEX_CLEANUP_FAILED");
        assertThat(store.nextDueAt(clock.instant())).contains(clock.instant().plusSeconds(30));
        clock.advance(Duration.ofSeconds(30));
        var retried = store.claimCleanup().orElseThrow();
        store.finishCleanup(retried, true, null);
        assertThat(store.nextDueAt(clock.instant())).isEmpty();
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
        var attempt = store.claimDue().orElseThrow().attempt();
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

    @Test
    void changedProjectionRulesRebuildVerifiedScopesFromTheFrozenInput() {
        new GenerationScenario(context).ruleChange();
    }

    @Test
    void aReceiptBindsTheWholeCandidateIdentityAndEndsAtRetirement() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:bound");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var claim = store.claimDue().orElseThrow();
        assertThat(store.markVerified(claim, new Verification("gtest", 3, "scope-bound", 1, 1, "sha256:bound"), 1))
                .isTrue();

        assertThat(store.lockCurrentReceipt(new ExecutionKey(candidate, 1))).isPresent();
        var driftedDigest = new Candidate(PublicationPort.Kind.COURSE, candidate.subjectId(),
                candidate.candidateId(), 1, "sha256:drifted");
        assertThat(store.lockCurrentReceipt(new ExecutionKey(driftedDigest, 1))).isEmpty();
        var driftedCandidate = new Candidate(PublicationPort.Kind.COURSE, candidate.subjectId(), UUID.randomUUID(),
                1, "sha256:bound");
        assertThat(store.lockCurrentReceipt(new ExecutionKey(driftedCandidate, 1))).isEmpty();

        store.retire(new PublicationPort.RetiredScope(candidate, "scope-bound"));
        assertThat(store.lockCurrentReceipt(new ExecutionKey(candidate, 1))).isEmpty();
    }

    @Test
    void sameGenerationVerificationsAndExactRetirementsAdvanceTheIndexRevision() {
        var store = context.getBean(IndexExecutionStore.class);
        var first = course("sha256:revision-one");
        store.register(new PublicationPort.Intent(first, null, null, null));
        var claim = store.claimDue().orElseThrow();
        // Claiming an ordinary attempt changes no searchable projection.
        assertThat(store.indexRevision()).isZero();

        assertThat(store.markVerified(claim,
                new Verification("gtest", 3, "scope-revision-one", 1, 1, "sha256:revision-one"), 1)).isTrue();
        assertThat(store.indexRevision()).isEqualTo(1);
        verified(store, "sha256:revision-two", "scope-revision-two");
        assertThat(store.indexRevision()).isEqualTo(2);

        var wrongDigest = new Candidate(PublicationPort.Kind.COURSE, first.subjectId(),
                first.candidateId(), first.publicationEpoch(), "sha256:wrong");
        assertThatThrownBy(() -> store.retire(new PublicationPort.RetiredScope(wrongDigest, "scope-revision-one")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.indexRevision()).isEqualTo(2);
        assertThat(store.lockLatestReceipt(first)).isPresent();

        store.retire(new PublicationPort.RetiredScope(first, "scope-revision-one"));
        assertThat(store.indexRevision()).isEqualTo(3);
        assertThat(store.lockLatestReceipt(first)).isEmpty();
        store.retire(new PublicationPort.RetiredScope(first, "scope-revision-one"));
        assertThat(store.indexRevision()).isEqualTo(3);
    }

    @Test
    void aBatchProjectionSwitchAdvancesTheIndexRevisionOncePerStatement() {
        var store = context.getBean(IndexExecutionStore.class);
        verified(store, "sha256:projection-one", "scope-projection-one");
        verified(store, "sha256:projection-two", "scope-projection-two");
        var jdbc = context.getBean(JdbcTemplate.class);
        long before = store.indexRevision();

        jdbc.update("""
                UPDATE search_index_attempt
                SET projection_generation = 'gtest-next', projection_dimensions = 4
                WHERE kind = 'COURSE' AND status = 'VERIFIED'
                """);
        assertThat(store.indexRevision()).isEqualTo(before + 1);

        jdbc.update("""
                UPDATE search_index_attempt SET projection_rules = 'text-next'
                WHERE kind = 'COURSE' AND status = 'VERIFIED'
                """);
        assertThat(store.indexRevision()).isEqualTo(before + 2);

        jdbc.update("""
                UPDATE search_index_attempt SET updated_at = updated_at
                WHERE kind = 'COURSE' AND status = 'VERIFIED'
                """);
        assertThat(store.indexRevision()).isEqualTo(before + 2);
    }

    @Test
    void oneBatchRebuildTransactionAdvancesTheIndexRevisionOnce() {
        var store = context.getBean(IndexExecutionStore.class);
        verified(store, "sha256:batch-one", "scope-batch-one");
        var jdbc = context.getBean(JdbcTemplate.class);
        long before = store.indexRevision();
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE search_index_attempt SET projection_rules = 'text-batch'
                    WHERE kind = 'COURSE' AND status = 'VERIFIED'
                    """);
            jdbc.update("""
                    UPDATE search_index_attempt
                    SET projection_digest = 'sha256:batch', projection_document_count = 1
                    WHERE kind = 'COURSE' AND status = 'VERIFIED'
                    """);
            assertThat(store.indexRevision()).isEqualTo(before + 1);
            status.setRollbackOnly();
        });
        assertThat(store.indexRevision()).isEqualTo(before);
    }

    @Test
    void anActiveGenerationSwitchAdvancesTheIndexRevisionOnce() {
        var store = context.getBean(IndexExecutionStore.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        long before = store.indexRevision();
        jdbc.update("""
                INSERT INTO search_embedding_generation
                (generation, model_id, vector_dimensions, index_name, generation_status)
                VALUES ('revision-a', 'model', 3, 'revision-a-index', 'PREPARED'),
                       ('revision-b', 'model', 4, 'revision-b-index', 'PREPARED')
                """);
        assertThat(store.indexRevision()).isEqualTo(before);

        jdbc.update("""
                UPDATE search_embedding_generation
                SET generation_status = 'ACTIVE', activated_at = now()
                WHERE generation = 'revision-a'
                """);
        assertThat(store.indexRevision()).isEqualTo(before + 1);

        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE search_embedding_generation
                    SET generation_status = 'RETIRED', cleanup_after = now()
                    WHERE generation = 'revision-a'
                    """);
            jdbc.update("""
                    UPDATE search_embedding_generation
                    SET generation_status = 'ACTIVE', activated_at = now()
                    WHERE generation = 'revision-b'
                    """);
        });
        assertThat(store.indexRevision()).isEqualTo(before + 2);
    }

    @Test
    void revisionChangesRollBackWithTheirTransaction() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:rollback");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var claim = store.claimDue().orElseThrow();
        var verification = new Verification("gtest", 3, "scope-rollback", 1, 1, "sha256:rollback");
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        long before = store.indexRevision();

        transactions.executeWithoutResult(status -> {
            assertThat(store.markVerified(claim, verification, 1)).isTrue();
            store.visibilityChanged();
            assertThat(store.indexRevision()).isEqualTo(before + 2);
            status.setRollbackOnly();
        });

        assertThat(store.indexRevision()).isEqualTo(before);
        assertThat(store.lockLatestReceipt(candidate)).isEmpty();

        var retired = verified(store, "sha256:rollback-retire", "scope-rollback-retire");
        long afterVerification = store.indexRevision();
        transactions.executeWithoutResult(status -> {
            store.retire(new PublicationPort.RetiredScope(retired, "scope-rollback-retire"));
            assertThat(store.indexRevision()).isEqualTo(afterVerification + 1);
            status.setRollbackOnly();
        });
        assertThat(store.indexRevision()).isEqualTo(afterVerification);
        assertThat(store.lockLatestReceipt(retired)).isPresent();
    }

    @Test
    void aBusinessVisibilityChangeAdvancesTheRevisionInsideItsTransaction() {
        var store = context.getBean(IndexExecutionStore.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        long before = store.indexRevision();
        assertThatThrownBy(store::visibilityChanged)
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);

        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> {
            store.visibilityChanged();
            assertThat(store.indexRevision()).isEqualTo(before + 1);
        });

        assertThat(store.indexRevision()).isEqualTo(before + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM search_index_attempt", Integer.class)).isZero();
    }

    @Test
    void theLatestReceiptFollowsAttemptAdvanceAndRejectsAnotherDigest() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:latest");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var first = store.claimDue().orElseThrow();
        assertThat(store.markVerified(first,
                new Verification("gtest", 3, "scope-latest", 1, 1, "sha256:latest"), 1)).isTrue();

        assertThat(store.lockLatestReceipt(candidate)).get()
                .extracting(receipt -> receipt.execution().attempt()).isEqualTo(1L);

        assertThat(store.requestRetry(candidate, "latest-receipt").attempt()).isEqualTo(2);
        assertThat(store.lockLatestReceipt(candidate)).isEmpty();
        assertThat(store.lockCurrentReceipt(first.attempt().key())).isEmpty();

        var second = store.claimDue().orElseThrow();
        assertThat(store.markVerified(second,
                new Verification("gtest", 3, "scope-latest-two", 1, 1, "sha256:latest"), 1)).isTrue();
        assertThat(store.lockLatestReceipt(candidate)).get()
                .extracting(receipt -> receipt.verification().indexScope())
                .isEqualTo("scope-latest-two");

        var drifted = new Candidate(PublicationPort.Kind.COURSE, candidate.subjectId(),
                candidate.candidateId(), candidate.publicationEpoch(), "sha256:drifted");
        assertThat(store.lockLatestReceipt(drifted)).isEmpty();

        store.retire(new PublicationPort.RetiredScope(candidate, "scope-latest-two"));
        assertThat(store.lockLatestReceipt(candidate)).isEmpty();
    }

    @Test
    void retiringAttemptOneScopeSupersedesAttemptTwoAndAnnouncesTheTerminalReceiptOnce() {
        var store = context.getBean(IndexExecutionStore.class);
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        var listener = new RecordingListener();
        context.addApplicationListener(listener);
        try {
            String digest = "sha256:pr87-retire";
            String scope = "scope-pr87-retire";
            var candidate = verified(store, digest, scope);
            assertThat(listener.events).containsExactly(candidate);
            listener.events.clear();

            var retry = store.requestRetry(candidate, "pr87-retry");
            assertThat(retry.attempt()).isEqualTo(2);
            var second = store.claimDue().orElseThrow();
            assertThat(second.attempt().attempt()).isEqualTo(2);
            store.markRetryable(second, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
            assertThat(listener.events).isEmpty();

            transactions.executeWithoutResult(status -> {
                store.retire(new PublicationPort.RetiredScope(candidate, scope));
                assertThat(listener.events).isEmpty();
                status.setRollbackOnly();
            });
            assertThat(listener.events).isEmpty();
            assertThat(store.lockLatestReceipt(candidate)).get()
                    .extracting(receipt -> receipt.outcome())
                    .isEqualTo(PublicationPort.Outcome.RETRYABLE_FAILURE);
            assertThat(store.lockCurrentReceipt(second.attempt().key())).get()
                    .extracting(receipt -> receipt.outcome())
                    .isEqualTo(PublicationPort.Outcome.RETRYABLE_FAILURE);

            transactions.executeWithoutResult(status -> {
                store.retire(new PublicationPort.RetiredScope(candidate, scope));
                assertThat(listener.events).isEmpty();
            });
            assertThat(listener.events).containsExactly(candidate);
            var latest = store.lockLatestReceipt(candidate).orElseThrow();
            assertThat(latest.execution()).isEqualTo(second.attempt().key());
            assertThat(latest.outcome()).isEqualTo(PublicationPort.Outcome.SUPERSEDED);
            assertThat(latest.failureCode()).isEqualTo("INDEX_SCOPE_RETIRED");
            var current = store.lockCurrentReceipt(second.attempt().key()).orElseThrow();
            assertThat(current).isEqualTo(latest);

            assertThat(store.lockCurrentReceipt(new ExecutionKey(candidate, 1))).isEmpty();
            var wrongDigest = new Candidate(candidate.kind(), candidate.subjectId(), candidate.candidateId(),
                    candidate.publicationEpoch(), "sha256:pr87-wrong");
            assertThat(store.lockLatestReceipt(wrongDigest)).isEmpty();
            assertThat(store.lockCurrentReceipt(new ExecutionKey(wrongDigest, 2))).isEmpty();

            store.retire(new PublicationPort.RetiredScope(candidate, scope));
            assertThat(listener.events).containsExactly(candidate);
            assertThat(store.lockLatestReceipt(candidate)).contains(latest);
            assertThat(store.lockCurrentReceipt(second.attempt().key())).contains(current);
        } finally {
            context.removeApplicationListener(listener);
        }
    }

    @Test
    void aRetryKeySharedByTwoFailedCandidatesAcceptsOnlyTheFirstContender() throws Exception {
        var store = context.getBean(IndexExecutionStore.class);
        var winner = failed(store, "sha256:key-winner");
        var loser = failed(store, "sha256:key-loser");

        try (var pool = Executors.newFixedThreadPool(2)) {
            var holder = openRetry(pool, store, winner, "shared-key", true);
            assertThat(holder.inserted().await(10, TimeUnit.SECONDS)).isTrue();
            var contender = openRetry(pool, store, loser, "shared-key", false);
            awaitBlockedSession(contender.backend().get(10, TimeUnit.SECONDS));
            holder.release().countDown();
            assertThat(holder.result().get(10, TimeUnit.SECONDS)).isEqualTo("ACCEPTED");
            assertThat(contender.result().get(10, TimeUnit.SECONDS))
                    .isEqualTo("A retry key cannot be reused for another candidate");
        }

        assertThat(attempts(winner)).isEqualTo(2);
        assertThat(attempts(loser)).isEqualTo(1);
        assertThat(store.requestRetry(winner, "shared-key").attempt()).isEqualTo(2);
        assertThatThrownBy(() -> store.requestRetry(loser, "shared-key"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A retry key cannot be reused for another candidate");
    }

    @Test
    void aRetryKeyReplayedForTheSameCandidateReturnsTheAcceptedExecution() throws Exception {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = failed(store, "sha256:key-replay");

        try (var pool = Executors.newFixedThreadPool(2)) {
            var holder = openRetry(pool, store, candidate, "replay-key", true);
            assertThat(holder.inserted().await(10, TimeUnit.SECONDS)).isTrue();
            var replay = openRetry(pool, store, candidate, "replay-key", false);
            awaitBlockedSession(replay.backend().get(10, TimeUnit.SECONDS));
            holder.release().countDown();
            assertThat(holder.result().get(10, TimeUnit.SECONDS)).isEqualTo("ACCEPTED");
            assertThat(replay.result().get(10, TimeUnit.SECONDS)).isEqualTo("ACCEPTED");
        }

        assertThat(attempts(candidate)).isEqualTo(2);
        assertThat(store.requestRetry(candidate, "replay-key").attempt()).isEqualTo(2);
    }

    @Test
    void aRetryIsNotAcceptedForAnotherInputOfTheSameCandidate() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = failed(store, "sha256:key-digest");
        assertThat(store.requestRetry(candidate, "digest-key").attempt()).isEqualTo(2);
        var rehashed = new Candidate(PublicationPort.Kind.COURSE, candidate.subjectId(), candidate.candidateId(), 1,
                "sha256:rehashed");

        assertThatThrownBy(() -> store.requestRetry(rehashed, "digest-key"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> store.requestRetry(rehashed, "another-key"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(attempts(candidate)).isEqualTo(2);
    }

    @Test
    void aClosedRecoveryGateStopsNewClaimsAndCleanups() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:gated");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        store.enqueueCleanup(pending(candidate), "scope-gated");

        runtime.fence();

        assertThat(store.claimDue()).isEmpty();
        assertThat(store.claimCleanup()).isEmpty();
        assertThat(attemptStatus(candidate)).isEqualTo("PENDING");
        assertThat(cleanupStatus("scope-gated")).isEqualTo("PENDING");

        runtime.rotate();

        assertThat(store.claimDue()).isPresent();
        assertThat(store.claimCleanup()).isPresent();
    }

    @Test
    void aClaimedExecutionWritesNothingAfterItsRecoveryEpochIsGone() {
        var store = context.getBean(IndexExecutionStore.class);
        var candidate = course("sha256:epoch");
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var claim = store.claimDue().orElseThrow();
        var verification = new Verification("gtest", 3, "scope-epoch", 1, 1, "sha256:epoch");

        runtime.rotate();

        assertThat(store.isCurrentRecovery(claim.recoveryEpoch())).isFalse();
        assertThat(store.markVerified(claim, verification, 1)).isFalse();
        store.markRetryable(claim, "INDEX_DEPENDENCY_UNAVAILABLE", Duration.ofSeconds(5));
        store.markExhausted(claim, "INDEX_DEPENDENCY_UNAVAILABLE");
        store.markSuperseded(claim, "INDEX_INPUT_CHANGED");
        assertThat(attemptStatus(candidate)).isEqualTo("RUNNING");
        assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                "SELECT count(*) FROM search_active_scope", Integer.class)).isZero();

        runtime.fence();

        assertThat(store.markVerified(claim, verification, 1)).isFalse();
    }

    @Test
    void aClaimedCleanupIsNotFinishedAfterTheRecoveryEpochChanges() {
        var store = context.getBean(IndexExecutionStore.class);
        store.enqueueCleanup(pending(course("sha256:cleanup-epoch")), "scope-cleanup-epoch");
        var cleanup = store.claimCleanup().orElseThrow();
        assertThat(cleanup.recoveryEpoch()).isEqualTo(runtime.epoch());

        runtime.rotate();

        assertThat(store.isCurrentRecovery(cleanup.recoveryEpoch())).isFalse();
        store.finishCleanup(cleanup, true, null);
        assertThat(cleanupStatus("scope-cleanup-epoch")).isEqualTo("RUNNING");
    }

    private static Candidate course(String digest) {
        return new Candidate(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, digest);
    }

    /** Registers a course candidate and leaves its first attempt verified with the given scope. */
    private static Candidate verified(IndexExecutionStore store, String digest, String scope) {
        var candidate = course(digest);
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        var claim = store.claimDue().orElseThrow();
        assertThat(store.markVerified(claim, new Verification("gtest", 3, scope, 1, 1, digest), 1)).isTrue();
        return candidate;
    }

    private static IndexAttempt pending(Candidate candidate) {
        return new IndexAttempt(candidate.kind(), candidate.subjectId(), candidate.candidateId(), 1, 1,
                candidate.inputDigest(), null, null, null, "PENDING", null, null, null, null, null, null, null, null, null);
    }

    /** Registers a candidate and ends its first attempt as exhausted, which is what an administrator retries. */
    private static Candidate failed(IndexExecutionStore store, String digest) {
        var candidate = course(digest);
        store.register(new PublicationPort.Intent(candidate, null, null, null));
        store.markExhausted(store.claimDue().orElseThrow(), "INDEX_DEPENDENCY_UNAVAILABLE");
        return candidate;
    }

    /**
     * requestRetry inside a transaction that optionally stays open until released, so a later contender
     * queues behind the key row or the candidate row this call has already locked.
     */
    private static OpenRetry openRetry(ExecutorService pool, IndexExecutionStore store, Candidate candidate,
            String key, boolean hold) {
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(hold ? 1 : 0);
        var backend = new CompletableFuture<Integer>();
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        Future<String> result = pool.submit(() -> settled(() -> transactions.executeWithoutResult(status -> {
            backend.complete(context.getBean(JdbcTemplate.class).queryForObject("SELECT pg_backend_pid()",
                    Integer.class));
            store.requestRetry(candidate, key);
            inserted.countDown();
            awaitRelease(release);
        })));
        return new OpenRetry(inserted, release, backend, result);
    }

    private static String settled(Runnable operation) {
        try {
            operation.run();
            return "ACCEPTED";
        } catch (IllegalStateException rejected) {
            // The rejection rolled the transaction back before it surfaced here.
            return rejected.getMessage();
        }
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The retry holder was not released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static void awaitBlockedSession(int pid) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(context.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid))) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        throw new AssertionError("The contender did not queue behind the retry holder");
    }

    private static int attempts(Candidate candidate) {
        return context.getBean(JdbcTemplate.class).queryForObject("""
                SELECT count(*) FROM search_index_attempt WHERE subject_id = ? AND candidate_id = ?
                """, Integer.class, candidate.subjectId(), candidate.candidateId());
    }

    private static String attemptStatus(Candidate candidate) {
        return context.getBean(JdbcTemplate.class).queryForObject("""
                SELECT status FROM search_index_attempt WHERE subject_id = ? AND candidate_id = ?
                """, String.class, candidate.subjectId(), candidate.candidateId());
    }

    private static String cleanupStatus(String scope) {
        return context.getBean(JdbcTemplate.class).queryForObject(
                "SELECT status FROM search_index_cleanup WHERE index_scope = ?", String.class, scope);
    }

    private static Instant cleanupNextAttemptAt(JdbcTemplate jdbc, String scope) {
        return jdbc.queryForObject(
                "SELECT next_attempt_at FROM search_index_cleanup WHERE index_scope = ?",
                (row, index) -> row.getTimestamp(1).toInstant(), scope);
    }

    private static Instant cleanupUpdatedAt(JdbcTemplate jdbc, String scope) {
        return jdbc.queryForObject("SELECT updated_at FROM search_index_cleanup WHERE index_scope = ?",
                (row, index) -> row.getTimestamp(1).toInstant(), scope);
    }

    private record OpenRetry(CountDownLatch inserted, CountDownLatch release, CompletableFuture<Integer> backend,
            Future<String> result) { }

    static final class RecordingListener implements ApplicationListener<ApplicationEvent> {
        final List<PublicationPort.Candidate> events = new ArrayList<>();

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            if (event instanceof PayloadApplicationEvent<?> payload
                    && payload.getPayload() instanceof PublicationPort.ReceiptAvailable receipt) {
                events.add(receipt.candidate());
            }
        }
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
        MutableRuntime runtimeStateStore() {
            return runtime;
        }

        @Bean
        IndexExecutionStore indexExecutionStore(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
                ApplicationEventPublisher events) {
            return new IndexExecutionStore(jdbc, clock, runtime, IndexWakeSignal.NONE, events);
        }

        @Bean
        IndexGenerationStore indexGenerationStore(JdbcTemplate jdbc) {
            return new IndexGenerationStore(jdbc);
        }

        @Bean
        GenerationRolloverStore generationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations,
                RuntimeStateStore runtime) {
            return new GenerationRolloverStore(jdbc, generations, runtime);
        }

        @Bean
        SnapshotStore snapshotStore(JdbcTemplate jdbc) {
            return new SnapshotStore(jdbc);
        }
    }

    /** In-memory recovery gate and epoch; the application reads the same port from PostgreSQL. */
    static final class MutableRuntime implements RuntimeStateStore {
        private volatile AsyncRuntimeState state = open();

        private static AsyncRuntimeState open() {
            return new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "index-it");
        }

        void reset() {
            state = open();
        }

        void fence() {
            state = new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, state.recoveryEpoch(), "index-it");
        }

        void rotate() {
            state = open();
        }

        UUID epoch() {
            return state.recoveryEpoch();
        }

        @Override
        public Optional<AsyncRuntimeState> current() {
            return Optional.of(state);
        }

        @Override
        public Optional<AsyncRuntimeState> lockCurrent() {
            // In-memory runtime has no row to lock; the IT drives the port directly.
            return current();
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
