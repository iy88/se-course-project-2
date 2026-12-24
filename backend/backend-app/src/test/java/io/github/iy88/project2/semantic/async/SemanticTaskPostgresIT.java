package io.github.iy88.project2.semantic.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.postgresql.AsyncOutboxEntity;
import io.github.iy88.project2.postgresql.AsyncRuntimeStateEntity;
import io.github.iy88.project2.postgresql.EventConsumerReceiptEntity;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.semantic.SemanticSettings;
import io.github.iy88.project2.semantic.async.SemanticTasks.Settlement;
import io.github.iy88.project2.semantic.async.SemanticDirty.NetworkState;

import jakarta.persistence.EntityManagerFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class SemanticTaskPostgresIT {
    private static final Instant START = Instant.parse("2026-12-20T12:00:00Z");
    private final MutableClock clock = new MutableClock();
    private final UUID epoch = UUID.randomUUID();
    private final String scope = UUID.randomUUID().toString();
    private String database;
    private JdbcTemplate bootstrap;
    private JdbcTemplate jdbc;
    private EntityManagerFactory factory;
    private SpringTransactionRunner tx;
    private JpaOutboxStore outbox;
    private JpaRuntimeStateStore runtime;
    private JpaConsumerReceiptStore receipts;
    private SemanticTasks tasks;

    @BeforeEach
    void setUp() throws Exception {
        var settings = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.dbInitEnvFile")))) {
            settings.load(reader);
        }
        String url = settings.getProperty("DATABASE_URL");
        assertThat(url).matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/[a-zA-Z0-9_]+");
        bootstrap = new JdbcTemplate(dataSource(url, settings));
        database = "semantic_task_" + UUID.randomUUID().toString().replace("-", "");
        bootstrap.execute("CREATE DATABASE " + database);
        var source = dataSource(url.substring(0, url.lastIndexOf('/') + 1) + database, settings);
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO async_runtime_state VALUES (true, 'OPEN', ?, 'test')", epoch);
        var configuration = new Configuration()
                .addAnnotatedClass(SemanticScope.class)
                .addAnnotatedClass(SemanticBatch.class)
                .addAnnotatedClass(AsyncOutboxEntity.class)
                .addAnnotatedClass(AsyncRuntimeStateEntity.class)
                .addAnnotatedClass(EventConsumerReceiptEntity.class)
                .setPhysicalNamingStrategy(new PhysicalNamingStrategySnakeCaseImpl());
        configuration.getProperties().put("hibernate.connection.datasource", source);
        factory = configuration.buildSessionFactory();
        var manager = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        tx = new SpringTransactionRunner(manager);
        outbox = new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager);
        runtime = new JpaRuntimeStateStore(entities);
        receipts = new JpaConsumerReceiptStore(entities);
        var env = new MockEnvironment().withProperty("SEMANTIC_VECTOR_WINDOW_SECONDS", "5")
                .withProperty("SEMANTIC_VECTOR_MAX_WAIT_SECONDS", "15")
                .withProperty("SEMANTIC_CORPUS_WINDOW_SECONDS", "5")
                .withProperty("SEMANTIC_PERSONAL_WINDOW_SECONDS", "5")
                .withProperty("SEMANTIC_NETWORK_WINDOW_SECONDS", "5")
                .withProperty("SEMANTIC_EXECUTION_ATTEMPT_TIMEOUT_SECONDS", "2")
                .withProperty("SEMANTIC_STATEMENT_TIMEOUT_MS", "500")
                .withProperty("SEMANTIC_TASK_TIMEOUT_SECONDS", "120")
                .withProperty("SEMANTIC_EXECUTION_MAX_ATTEMPTS", "2");
        tasks = new SemanticTasks(entities, outbox, runtime, new SemanticSettings(env), clock);
    }

    @AfterEach
    void tearDown() {
        if (factory != null) {
            factory.close();
        }
        if (bootstrap != null && database != null) {
            bootstrap.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    @Test
    void concurrentWindowsPreservePendingDeadlineAndRejectLateAttemptsAcrossContinuation() throws Exception {
        try (var executor = Executors.newFixedThreadPool(5)) {
            var updates = new ArrayList<Future<?>>();
            for (int i = 0; i < 9; i++) {
                updates.add(executor.submit(this::mark));
            }
            for (var update : updates) {
                update.get(10, TimeUnit.SECONDS);
            }
        }
        assertThat(revision("dirty_revision")).isEqualTo(9);
        assertThat(countTasks()).isOne();

        markAt(4);
        var original = deliveryAt(5);
        assertThat(claim(original, false).settlement()).isEqualTo(Settlement.ACK);
        assertThat(claim(original, true).settlement()).isEqualTo(Settlement.ACK);
        var wake = deliveryAt(9);
        var attemptA = claim(wake, false).attempt();
        assertThat(attemptA.capturedTo()).isEqualTo(10);
        markAt(10);
        assertThat(revision("pending_from_revision")).isEqualTo(11);
        var attemptB = claim(wake, true).attempt();
        assertThat(attemptB.executionEpoch()).isEqualTo(2);
        assertThat(commit(attemptA, PageResult.complete())).isEqualTo(Settlement.CLOSE);
        assertThat(commit(attemptB, PageResult.next("{\"page\":1}"))).isEqualTo(Settlement.ACK);
        markAt(11);

        var nextPage = deliveryAt(11);
        var attemptC = claim(nextPage, false).attempt();
        assertThat(attemptC.pageAttempt()).isOne();
        assertThat(attemptC.checkpoint()).contains("\"page\": 1");
        assertThat(attemptC.capturedTo()).isEqualTo(10);
        assertThat(commit(attemptC, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(revision("processed_revision")).isEqualTo(10);
        assertThat(windowTimestamp("pending_first_dirty_at")).isEqualTo(START.plusSeconds(10));
        assertThat(windowTimestamp("pending_last_dirty_at")).isEqualTo(START.plusSeconds(11));
        assertThat(windowTimestamp("pending_hard_due_at")).isEqualTo(START.plusSeconds(25));
        assertThat(windowTimestamp("pending_due_at")).isEqualTo(START.plusSeconds(16));
        assertThat(outbox.due(epoch, route(), 10, at(15))).isEmpty();

        var pending = claim(deliveryAt(16), false).attempt();
        assertThat(pending.capturedFrom()).isEqualTo(11);
        assertThat(pending.capturedTo()).isEqualTo(12);
        assertThat(commit(pending, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(revision("processed_revision")).isEqualTo(12);
        assertThat(tasks.updating(SemanticTaskType.VECTOR, scope)).isFalse();
    }

    @Test
    void continuousUpdatesStopExtendingTheWindowAtTheHardDeadline() {
        markAt(0);
        markAt(4);
        markAt(8);
        markAt(12);
        markAt(16);
        assertThat(countTasks()).isOne();
        assertThat(windowTimestamp("pending_due_at")).isEqualTo(START.plusSeconds(15));
        assertThat(windowTimestamp("pending_hard_due_at")).isEqualTo(START.plusSeconds(15));
        var claim = claim(deliveryAt(16), false);
        assertThat(claim.attempt().capturedFrom()).isOne();
        assertThat(claim.attempt().capturedTo()).isEqualTo(5);
        assertThat(commit(claim.attempt(), PageResult.discard())).isEqualTo(Settlement.ACK);
        assertThat(revision("dirty_revision")).isEqualTo(5);
        assertThat(revision("processed_revision")).isZero();
        var replacement = claim(deliveryAt(21), false).attempt();
        assertThat(replacement.capturedFrom()).isOne();
        assertThat(replacement.capturedTo()).isEqualTo(5);
        assertThat(commit(replacement, PageResult.complete())).isEqualTo(Settlement.ACK);
    }

    @Test
    void retriesDeadLetterExhaustedBatchAndKeepLaterFacts() {
        markAt(0);
        var first = claim(deliveryAt(5), false).attempt();
        markAt(6);
        assertThat(tx.inTransaction(() -> tasks.retry(first))).isEqualTo(Settlement.ACK);
        var retry = claim(deliveryAt(11), false).attempt();
        assertThat(retry.executionEpoch()).isEqualTo(2);
        assertThat(tx.inTransaction(() -> tasks.retry(retry))).isEqualTo(Settlement.ACK);
        assertThat(revision("processed_revision")).isZero();
        assertThat(revision("pending_from_revision")).isOne();
        assertThat(windowTimestamp("pending_hard_due_at")).isEqualTo(START.plusSeconds(21));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM async_outbox WHERE routing_key = ?
                """, Integer.class, SemanticTopology.DEAD_ROUTE)).isOne();
        var replacement = claim(deliveryAt(11), false).attempt();
        assertThat(replacement.capturedFrom()).isEqualTo(1);
        assertThat(replacement.capturedTo()).isEqualTo(2);
        assertThat(commit(replacement, PageResult.complete())).isEqualTo(Settlement.ACK);
    }

    @Test
    void eventReceiptAndDirtyAreAtomicAndStartupRefreshesWithinTheSameEpoch() {
        var producer = new SemanticEventOutbox(outbox, runtime);
        tx.inTransaction(() -> {
            producer.courseChanged(UUID.fromString(scope), "published-1", at(0));
            producer.courseChanged(UUID.fromString(scope), "published-1", at(0));
            return null;
        });
        var route = new OutboxRoute(SemanticTopology.EVENT_EXCHANGE, SemanticTopology.COURSE_CHANGED);
        var records = outbox.due(epoch, route, 10, at(0));
        assertThat(records).hasSize(1);
        var events = new SemanticEvents(runtime, receipts, tx, tasks, clock);
        var failure = new SemanticEvents(runtime, receipts, tx, new SemanticDirty() {
            @Override
            public void mark(SemanticTaskType type, String key, String generation, Long revision) {
                tasks.mark(type, key);
                throw new IllegalStateException("abort receipt transaction");
            }

            @Override
            public void awaitFirstPublication(UUID courseId) {
                throw new AssertionError("Unexpected bootstrap");
            }

            @Override
            public boolean updating(SemanticTaskType type, String key) {
                return false;
            }

            @Override
            public boolean dispatchLearner(String generation, long revision, UUID accountId, UUID batchId) {
                return false;
            }
        }, clock);
        var envelope = records.getFirst().envelope();
        assertThatThrownBy(() -> failure.consume(envelope))
                .isInstanceOf(IllegalStateException.class);
        assertThat(countTasks()).isZero();
        assertThat(events.consume(envelope)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(events.consume(envelope)).isEqualTo(DeliveryDisposition.DUPLICATE);
        assertThat(revision("dirty_revision")).isOne();

        events.bootstrap();
        events.bootstrap();
        assertThat(jdbc.queryForObject("SELECT dirty_revision FROM semantic_compute_state WHERE scope_key = '*'",
                Long.class)).isOne();
        var restarted = new SemanticEvents(runtime, receipts, tx, tasks, clock);
        jdbc.update("UPDATE async_runtime_state SET gate_state = 'FENCED'");
        restarted.bootstrap();
        assertThat(scopeRevision("dirty_revision", "*")).isOne();
        jdbc.update("UPDATE async_runtime_state SET gate_state = 'OPEN'");
        restarted.recover(UUID.randomUUID());
        assertThat(scopeRevision("dirty_revision", "*")).isOne();
        restarted.recover(epoch);
        restarted.recover(epoch);
        assertThat(scopeRevision("dirty_revision", "*")).isEqualTo(2);
        UUID nextEpoch = UUID.randomUUID();
        jdbc.update("UPDATE async_runtime_state SET recovery_epoch = ?", nextEpoch);
        assertThat(events.consume(envelope)).isEqualTo(DeliveryDisposition.STALE);
        events.recover(epoch);
        assertThat(scopeRevision("dirty_revision", "*")).isEqualTo(2);
        events.recover(nextEpoch);
        events.recover(nextEpoch);
        assertThat(scopeRevision("dirty_revision", "*")).isEqualTo(3);
    }

    @Test
    void startupWakesDelayedWorkAndItsDescendantsWithoutChangingOrdinaryWindows() {
        markAt(0);
        at(1);
        var events = new SemanticEvents(runtime, receipts, tx, tasks, clock);
        events.bootstrap();
        events.bootstrap();
        var scan = claim(deliveryAt(1, route(SemanticTaskType.VECTOR, "*")), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.commit(scan, () -> {
            tasks.mark(SemanticTaskType.VECTOR, scope);
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);
        markAt(1);
        var wake = deliveryAt(1);
        assertThat(wake.dispatchNo()).isEqualTo(2);
        var course = claim(wake, false).attempt();
        assertThat(course.capturedTo()).isEqualTo(3);
        String gen = "bootstrap";
        assertThat(tx.inTransaction(() -> tasks.commit(course, () -> {
            tasks.mark(SemanticTaskType.NETWORK, gen, gen, 1L);
            tasks.mark(SemanticTaskType.CORPUS, gen, gen, 1L);
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);
        var network = claim(deliveryAt(1, route(SemanticTaskType.NETWORK, gen)), false).attempt();
        assertThat(commit(network, PageResult.complete())).isEqualTo(Settlement.ACK);
        var corpus = claim(deliveryAt(1, route(SemanticTaskType.CORPUS, gen)), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.commit(corpus, () -> {
            tasks.dispatchLearner(gen, 1, UUID.fromString(scope), corpus.batchId());
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);
        var personal = claim(deliveryAt(1, route(SemanticTaskType.PERSONAL, scope)), false).attempt();
        assertThat(commit(personal, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(claim(deliveryAt(5), false).settlement()).isEqualTo(Settlement.ACK);
        markAt(6);
        assertThat(outbox.due(epoch, route(), 20, at(10))).isEmpty();
        assertThat(claim(deliveryAt(11), false).attempt().capturedTo()).isEqualTo(4);
    }

    @Test
    void unpublishedCourseWaitsForItsEventThenSkipsOnlyTheFirstWindow() {
        tx.inTransaction(() -> {
            tasks.awaitFirstPublication(UUID.fromString(scope));
            tasks.awaitFirstPublication(UUID.fromString(scope));
            return null;
        });
        assertThat(countTasks()).isZero();
        assertThat(tasks.updating(SemanticTaskType.VECTOR, scope)).isFalse();
        markAt(100);
        var first = claim(deliveryAt(100), false).attempt();
        markAt(101);
        assertThat(commit(first, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(outbox.due(epoch, route(), 20, at(105))).isEmpty();
        assertThat(claim(deliveryAt(106), false).attempt().capturedFrom()).isEqualTo(2);
    }

    @Test
    void publicationRacingTheBootstrapPageAdvancesItsExistingWakeOnce() {
        markAt(0);
        at(1);
        tx.inTransaction(() -> {
            tasks.awaitFirstPublication(UUID.fromString(scope));
            tasks.awaitFirstPublication(UUID.fromString(scope));
            return null;
        });
        var fast = deliveryAt(1);
        assertThat(fast.dispatchNo()).isEqualTo(2);
        assertThat(claim(deliveryAt(5), false).settlement()).isEqualTo(Settlement.ACK);
        assertThat(claim(fast, false).attempt()).isNotNull();
    }

    @Test
    void onlyRecoveryRedispatchesAnUnchangedCorpusAndPreservesPersonalPendingWork() {
        String generation = "stable-model";
        long revision = 7;
        UUID learner = UUID.fromString(scope);
        var corpusRoute = route(SemanticTaskType.CORPUS, generation);
        var personalRoute = route(SemanticTaskType.PERSONAL, scope);
        markScope(SemanticTaskType.CORPUS, generation, generation, revision);
        var firstScan = claim(deliveryAt(5, corpusRoute), false).attempt();

        assertThatThrownBy(() -> tx.inTransaction(() -> tasks.commit(firstScan, () -> {
            assertThat(tasks.dispatchLearner(generation, revision, learner, firstScan.batchId())).isTrue();
            throw new IllegalStateException("rollback the page");
        }))).isInstanceOf(SemanticTasks.PageWriteFailure.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM semantic_recommend_dispatch_receipt",
                Integer.class)).isZero();
        assertThat(tx.inTransaction(() -> tasks.commit(firstScan, () -> {
            assertThat(tasks.dispatchLearner(generation, revision, learner, firstScan.batchId())).isTrue();
            assertThat(tasks.dispatchLearner(generation, revision, learner, firstScan.batchId())).isFalse();
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);

        markScope(SemanticTaskType.CORPUS, generation, generation, revision);
        var firstPersonalDelivery = deliveryAt(10, personalRoute);
        var firstPersonal = claim(firstPersonalDelivery, false).attempt();
        var secondScan = claim(deliveryAt(10, corpusRoute), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.commit(secondScan, () -> {
            assertThat(tasks.dispatchLearner(generation, revision, learner, secondScan.batchId())).isFalse();
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);
        assertThat(scopeRevision("dirty_revision", scope)).isOne();
        assertThat(jdbc.queryForObject("SELECT batch_id FROM semantic_recommend_dispatch_receipt",
                UUID.class)).isEqualTo(firstScan.batchId());

        tx.inTransaction(() -> {
            tasks.markRecovery(generation, revision);
            return null;
        });
        var recoveryScan = claim(deliveryAt(15, corpusRoute), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.commit(recoveryScan, () -> {
            assertThat(tasks.dispatchLearner(generation, revision, learner, recoveryScan.batchId())).isTrue();
            assertThat(tasks.dispatchLearner(generation, revision, learner, recoveryScan.batchId())).isFalse();
            return PageResult.complete();
        }))).isEqualTo(Settlement.ACK);
        assertThat(jdbc.queryForObject("SELECT batch_id FROM semantic_recommend_dispatch_receipt",
                UUID.class)).isEqualTo(recoveryScan.batchId());

        var exhaustedPersonal = claim(firstPersonalDelivery, true).attempt();
        assertThat(commit(firstPersonal, PageResult.complete())).isEqualTo(Settlement.CLOSE);
        assertThat(tx.inTransaction(() -> tasks.retry(exhaustedPersonal))).isEqualTo(Settlement.ACK);
        assertThat(windowTimestamp("pending_first_dirty_at")).isEqualTo(START.plusSeconds(15));
        assertThat(scopeRevision("pending_from_revision", scope)).isOne();
        var replacement = claim(deliveryAt(20, personalRoute), false).attempt();
        assertThat(replacement.capturedTo()).isEqualTo(2);
        assertThat(commit(replacement, PageResult.complete())).isEqualTo(Settlement.ACK);
    }

    @Test
    void unavailableFrozenSourceStopsAtTheAttemptLimitUntilNewFactsArrive() {
        markAt(0);
        var initial = claim(deliveryAt(5), false).attempt();
        assertThat(commit(initial, PageResult.next("{\"frozen\":1}"))).isEqualTo(Settlement.ACK);
        var failedPage = claim(deliveryAt(5), false).attempt();
        assertThat(commit(failedPage, PageResult.unavailable())).isEqualTo(Settlement.ACK);
        var retry = claim(deliveryAt(10), false).attempt();
        assertThat(retry.batchId()).isEqualTo(initial.batchId());
        assertThat(retry.checkpoint()).isEqualTo(failedPage.checkpoint());
        assertThat(jdbc.queryForObject("""
                SELECT task_deadline_at FROM semantic_compute_batch WHERE batch_id = ?
                """, OffsetDateTime.class, retry.batchId()).toInstant()).isEqualTo(START.plusSeconds(125));
        assertThat(commit(retry, PageResult.unavailable())).isEqualTo(Settlement.ACK);
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.FAILED);
        assertThat(revision("processed_revision")).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT last_error_code FROM semantic_compute_batch WHERE batch_id = ?
                """, String.class, retry.batchId())).isEqualTo("SOURCE_MANIFEST_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM semantic_compute_batch", Integer.class)).isOne();
        assertThat(outbox.due(epoch, route(), 10, at(60))).isEmpty();

        markAt(61);
        var replacement = claim(deliveryAt(66), false).attempt();
        assertThat(replacement.batchId()).isNotEqualTo(initial.batchId());
        assertThat(replacement.capturedFrom()).isOne();
        assertThat(replacement.capturedTo()).isEqualTo(2);
        assertThat(replacement.checkpoint()).isNull();
        assertThat(commit(replacement, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.IDLE);
    }

    @Test
    void unavailableFrozenSourceStillDispatchesAnIndependentPendingWindow() {
        markAt(0);
        var initial = claim(deliveryAt(5), false).attempt();
        assertThat(commit(initial, PageResult.unavailable())).isEqualTo(Settlement.ACK);
        markAt(6);
        var retry = claim(deliveryAt(10), false).attempt();
        assertThat(commit(retry, PageResult.unavailable())).isEqualTo(Settlement.ACK);
        assertThat(windowTimestamp("pending_first_dirty_at")).isEqualTo(START.plusSeconds(6));
        assertThat(windowTimestamp("pending_hard_due_at")).isEqualTo(START.plusSeconds(21));
        var replacement = claim(deliveryAt(11), false).attempt();
        assertThat(replacement.capturedFrom()).isOne();
        assertThat(replacement.capturedTo()).isEqualTo(2);
        assertThat(commit(replacement, PageResult.complete())).isEqualTo(Settlement.ACK);
    }

    @Test
    void networkStateFiltersGenerationsAndOldEpochsAndClearsCoveredFailures() {
        String generation = "active-model";
        var networkRoute = route(SemanticTaskType.NETWORK, generation);
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.IDLE);
        markScope(SemanticTaskType.NETWORK, generation, generation, 7);
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.UPDATING);
        assertThat(tasks.networkState("other-model")).isEqualTo(NetworkState.IDLE);

        failNetwork(networkRoute, 5);
        assertThat(tasks.networkState(generation)).isEqualTo(NetworkState.FAILED);
        assertThat(tasks.networkState("other-model")).isEqualTo(NetworkState.IDLE);
        markScope(SemanticTaskType.NETWORK, generation, generation, 7);
        assertThat(tasks.networkState(generation)).isEqualTo(NetworkState.UPDATING);
        var recovery = claim(deliveryAt(15, networkRoute), false).attempt();
        assertThat(commit(recovery, PageResult.complete())).isEqualTo(Settlement.ACK);
        assertThat(tasks.networkState(generation)).isEqualTo(NetworkState.IDLE);

        markScope(SemanticTaskType.NETWORK, generation, generation, 8);
        failNetwork(networkRoute, 20);
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.FAILED);
        jdbc.update("UPDATE async_runtime_state SET recovery_epoch = ?", UUID.randomUUID());
        assertThat(tasks.networkState(null)).isEqualTo(NetworkState.IDLE);
        markAt(27);
        assertThat(tasks.networkState(generation)).isEqualTo(NetworkState.UPDATING);
    }

    private void failNetwork(OutboxRoute networkRoute, int atSeconds) {
        var first = claim(deliveryAt(atSeconds, networkRoute), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.retry(first))).isEqualTo(Settlement.ACK);
        var retry = claim(deliveryAt(atSeconds + 5, networkRoute), false).attempt();
        assertThat(tx.inTransaction(() -> tasks.retry(retry))).isEqualTo(Settlement.ACK);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @EnabledIf("rabbitAvailable")
    void redeliversBeforeStalledCodeReturnsAndLaterEventsRecover(boolean withStandby) throws Exception {
        var rabbit = rabbitClient();
        var attempts = new AtomicInteger();
        var firstCommit = new AtomicInteger();
        var secondCommit = new CountDownLatch(1);
        var firstReturned = new CountDownLatch(1);
        var releaseFirst = new CompletableFuture<Void>();
        var workerEvents = new SemanticEvents(runtime, receipts, tx, tasks, clock);
        SemanticPageCalculator calculator = (type, key, generation, revision, batch, checkpoint, pageAttempt) -> {
            int run = attempts.incrementAndGet();
            assertThat(pageAttempt).isEqualTo(run == 2 ? 2 : 1);
            if (run == 1) {
                releaseFirst.join();
                firstReturned.countDown();
                return () -> {
                    firstCommit.incrementAndGet();
                    return PageResult.complete();
                };
            }
            return run == 2 ? () -> {
                secondCommit.countDown();
                return PageResult.unavailable();
            } : PageResult::complete;
        };
        var processing = new SemanticWorker(tasks, calculator, tx, clock);
        var publisherConnection = new CachingConnectionFactory(rabbitClient());
        publisherConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publisherConnection.setPublisherReturns(true);
        var transport = new OutboxRabbitTransport(new RabbitPublisher(publisherConnection), Duration.ofSeconds(5));
        var publisher = new OutboxPublisher(outbox, transport, new MessageEnvelopeCodec());
        try (var client = rabbit.newConnection();
                var channel = client.createChannel()) {
            declareSemanticQueues(channel);
            try (var messaging = new SemanticMessaging(new CachingConnectionFactory(rabbitClient()),
                        1, Duration.ofSeconds(2), processing, workerEvents);
                    var standby = withStandby ? new SemanticMessaging(new CachingConnectionFactory(rabbitClient()),
                        1, Duration.ofSeconds(2), processing, workerEvents) : null) {
                at(100);
                messaging.start();
                if (standby != null) {
                    standby.start();
                }
                publishCourseChanged(publisher, "first-publication", 0);
                assertThat(publisher.publishDue(epoch, route(), 10, at(5)).published()).isOne();
                try {
                    assertThat(secondCommit.await(20, TimeUnit.SECONDS)).isTrue();
                    assertThat(attempts.get()).isEqualTo(2);
                    assertThat(firstReturned.getCount()).isOne();
                } finally {
                    releaseFirst.complete(null);
                }
                assertThat(firstReturned.await(5, TimeUnit.SECONDS)).isTrue();
                awaitState(() -> "FAILED".equals(jdbc.queryForObject("""
                        SELECT compute_batch_status FROM semantic_compute_batch WHERE scope_key = ?
                        """, String.class, scope)));
                assertThat(publisher.publishDue(epoch, route(), 10, at(30)).published()).isZero();
                assertThat(jdbc.queryForObject("""
                        SELECT execution_epoch FROM semantic_compute_batch WHERE scope_key = ?
                        """, Long.class, scope)).isEqualTo(2);
                publishCourseChanged(publisher, "replacement-publication", 31);
                assertThat(publisher.publishDue(epoch, route(), 10, at(36)).published()).isOne();
                awaitState(() -> revision("processed_revision") == 2);
            }
            assertThat(firstCommit.get()).isZero();
            assertThat(attempts.get()).isEqualTo(3);
            assertThat(channel.queueDeclarePassive(SemanticTopology.taskQueue(SemanticTopology.shard(scope)))
                    .getMessageCount()).isZero();
            deleteSemanticQueues(channel);
        } finally {
            releaseFirst.complete(null);
            publisherConnection.destroy();
        }
    }

    private void publishCourseChanged(OutboxPublisher publisher, String version, int occurredAt) throws Exception {
        var producer = new SemanticEventOutbox(outbox, runtime);
        tx.inTransaction(() -> {
            producer.courseChanged(UUID.fromString(scope), version, at(occurredAt));
            return null;
        });
        var route = new OutboxRoute(SemanticTopology.EVENT_EXCHANGE, SemanticTopology.COURSE_CHANGED);
        assertThat(publisher.publishDue(epoch, route, 10, clock.instant()).published()).isOne();

        awaitState(() -> tasks.updating(SemanticTaskType.VECTOR, scope));
    }

    private static void awaitState(BooleanSupplier reached) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!reached.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(reached.getAsBoolean()).isTrue();
    }

    private static boolean rabbitAvailable() {
        return System.getProperty("it.semanticRabbitPort") != null
                || System.getenv("QUESTION_TEST_RABBIT_PORT") != null;
    }

    private static ConnectionFactory rabbitClient() {
        var factory = new ConnectionFactory();
        factory.setHost("127.0.0.1");
        Integer isolatedPort = Integer.getInteger("it.semanticRabbitPort");
        if (isolatedPort == null) {
            factory.setPort(Integer.parseInt(System.getenv("QUESTION_TEST_RABBIT_PORT")));
            factory.setUsername(System.getenv("QUESTION_TEST_RABBIT_USERNAME"));
            factory.setPassword(System.getenv("QUESTION_TEST_RABBIT_PASSWORD"));
        } else {
            factory.setPort(isolatedPort);
        }
        factory.setAutomaticRecoveryEnabled(false);
        return factory;
    }

    private static void deleteSemanticQueues(Channel channel) throws Exception {
        channel.queueDelete(SemanticTopology.EVENT_QUEUE);
        for (int shard = 0; shard < SemanticTopology.SHARDS; shard++) {
            channel.queueDelete(SemanticTopology.taskQueue(shard));
        }
    }

    private static void declareSemanticQueues(Channel channel) throws Exception {
        channel.exchangeDeclare(SemanticTopology.TASK_EXCHANGE, "direct", true);
        channel.exchangeDeclare(SemanticTopology.EVENT_EXCHANGE, "topic", true);
        var arguments = Map.<String, Object>of("x-queue-type", "quorum", "x-quorum-initial-group-size", 1,
                "x-single-active-consumer", true, "x-delivery-limit", -1);
        channel.queueDeclare(SemanticTopology.EVENT_QUEUE, true, false, false, arguments);
        for (String event : SemanticTopology.EVENTS) {
            channel.queueBind(SemanticTopology.EVENT_QUEUE, SemanticTopology.EVENT_EXCHANGE, event);
        }
        for (int shard = 0; shard < SemanticTopology.SHARDS; shard++) {
            String queue = SemanticTopology.taskQueue(shard);
            channel.queueDeclare(queue, true, false, false, arguments);
            for (String task : SemanticTopology.TASKS) {
                channel.queueBind(queue, SemanticTopology.TASK_EXCHANGE, SemanticTopology.taskKey(task, shard));
            }
        }
    }

    private static PGSimpleDataSource dataSource(String url, Properties settings) {
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(settings.getProperty("DATABASE_USERNAME"));
        source.setPassword(settings.getProperty("DATABASE_PASSWORD"));
        return source;
    }

    private void mark() {
        tx.inTransaction(() -> {
            tasks.mark(SemanticTaskType.VECTOR, scope);
            return null;
        });
    }

    private void markAt(int seconds) {
        at(seconds);
        mark();
    }

    private Instant at(int seconds) {
        clock.now = START.plusSeconds(seconds);
        return clock.now;
    }

    private OutboxRoute route() {
        return route(SemanticTaskType.VECTOR, scope);
    }

    private static OutboxRoute route(SemanticTaskType type, String key) {
        return new OutboxRoute(SemanticTopology.TASK_EXCHANGE,
                SemanticTopology.taskKey(type.route(), SemanticTopology.shard(key)));
    }

    private void markScope(SemanticTaskType type, String key, String generation, long revision) {
        tx.inTransaction(() -> {
            tasks.mark(type, key, generation, revision);
            return null;
        });
    }

    private MessageEnvelope deliveryAt(int seconds) {
        return deliveryAt(seconds, route());
    }

    private MessageEnvelope deliveryAt(int seconds, OutboxRoute route) {
        var records = outbox.due(epoch, route, 20, at(seconds));
        assertThat(records).hasSize(1);
        var envelope = records.getFirst().envelope();
        outbox.recordConfirmed(envelope.messageId(), epoch, clock.instant());
        return envelope;
    }

    private SemanticTasks.Claim claim(MessageEnvelope envelope, boolean redelivered) {
        return tx.inTransaction(() -> tasks.claim(envelope, redelivered));
    }

    private Settlement commit(SemanticTasks.Attempt attempt, PageResult pageResult) {
        return tx.inTransaction(() -> tasks.commit(attempt, () -> pageResult));
    }

    private long countTasks() {
        return jdbc.queryForObject("SELECT count(*) FROM async_outbox WHERE kind = 'TASK'", Long.class);
    }

    private long revision(String column) {
        return scopeRevision(column, scope);
    }

    private long scopeRevision(String column, String key) {
        return jdbc.queryForObject("SELECT " + column + " FROM semantic_compute_state WHERE scope_key = ?",
                Long.class, key);
    }

    private Instant windowTimestamp(String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM semantic_compute_state WHERE scope_key = ?",
                OffsetDateTime.class, scope).toInstant();
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now = START;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
