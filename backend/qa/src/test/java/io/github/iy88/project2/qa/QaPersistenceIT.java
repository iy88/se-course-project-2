package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Exercises the QA session domain against a disposable PostgreSQL database using the formal
 * Flyway migrations. Run with -Dit.dbInitEnvFile=<admin env file>.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaPersistenceIT {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000012");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000031");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000032");

    private JdbcTemplate adminJdbc;
    private String database;
    private Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_qa_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
        assertThat(Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted).isPositive();
        assertThat(Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted).isZero();
        new JdbcTemplate(source).update("""
                INSERT INTO public.async_runtime_state
                    (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'qa-it')
                """, UUID.randomUUID());
        new JdbcTemplate(source).execute("""
                CREATE TABLE qa_test_dependency_state (
                    singleton boolean PRIMARY KEY,
                    state text NOT NULL,
                    reason text
                )
                """);
        new JdbcTemplate(source).update(
                "INSERT INTO qa_test_dependency_state (singleton, state) VALUES (true, 'VALID')");
        fixture = Fixture.open(source);
    }

    @AfterEach
    void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void rejectsConcurrentDuplicateAndCompetingRequests() throws Exception {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        UUID requestId = UUID.randomUUID();
        GenerationCommand ask = new GenerationCommand(requestId, "ASK", "并发提问", null, new GenerationBase(null, "0"), null);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<QaViews.GenerationAccepted> first = pool.submit(() -> {
                start.await();
                return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, ask);
            });
            Future<QaViews.GenerationAccepted> second = pool.submit(() -> {
                start.await();
                return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, ask);
            });
            start.countDown();
            QaViews.GenerationAccepted one = first.get(10, TimeUnit.SECONDS);
            QaViews.GenerationAccepted two = second.get(10, TimeUnit.SECONDS);
            assertThat(one.questionVersionId()).isEqualTo(two.questionVersionId());
            assertThat(one.answerVersionId()).isEqualTo(two.answerVersionId());
            assertThat(fixture.count("qa_question_version")).isEqualTo(1);
            assertThat(fixture.count("qa_answer_version")).isEqualTo(1);
            assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
            assertThat(fixture.count("async_outbox")).isEqualTo(1);
            assertThat(fixture.intake.createdFor(sessionId)).hasSize(1);
            assertThat(fixture.dependencies.probeInTransaction).isFalse();
            assertThat(fixture.dependencies.lockInTransaction).isTrue();
            assertThat(fixture.dependencies.validateInTransaction).isTrue();
            UUID activityEventId = fixture.jdbc.queryForObject(
                    "SELECT event_id FROM qa_question_activity", UUID.class);
            assertThat(fixture.jdbc.queryForObject(
                    "SELECT routing_key FROM async_outbox", String.class))
                    .isEqualTo(fixture.activityRoute.expectedRoutingKey(activityEventId));

            fixture.complete(sessionId, one.answerVersionId(), "COMPLETED", null);
            UUID secondRequest = UUID.randomUUID();
            UUID thirdRequest = UUID.randomUUID();
            CountDownLatch competing = new CountDownLatch(1);
            Future<Object> left = pool.submit(() -> {
                competing.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(secondRequest, "ASK", "竞争一", null, new GenerationBase(one.answerVersionId(), "2"), null));
                } catch (RuntimeException failure) {
                    return failure;
                }
            });
            Future<Object> right = pool.submit(() -> {
                competing.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(thirdRequest, "ASK", "竞争二", null, new GenerationBase(one.answerVersionId(), "2"), null));
                } catch (RuntimeException failure) {
                    return failure;
                }
            });
            competing.countDown();
            Object leftResult = left.get(10, TimeUnit.SECONDS);
            Object rightResult = right.get(10, TimeUnit.SECONDS);
            assertThat(List.of(leftResult, rightResult).stream()
                    .filter(item -> item instanceof QaFailure)).hasSize(1);
            QaFailure conflict = (QaFailure) List.of(leftResult, rightResult).stream()
                    .filter(item -> item instanceof QaFailure).findFirst().orElseThrow();
            assertThat(conflict.code()).isEqualTo("GENERATION_IN_PROGRESS");
            assertThat(fixture.intake.createdFor(sessionId)).hasSize(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void serializesArchiveWithFeedbackBindingAndExposesPorts() throws Exception {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "原始问题", null, new GenerationBase(null, "0"), null));
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);
        fixture.content.put(accepted.answerVersionId(), "内部思考", "对外正文", List.of());

        QaPorts.AccessStamp stamp = ports.authorizeSubscription(OWNER, sessionId, UUID.randomUUID());
        assertThat(stamp.ownerId()).isEqualTo(OWNER);
        assertThat(stamp.historyRevision()).isEqualTo(2);
        assertThatThrownBy(() -> ports.authorizeSubscription(OTHER, sessionId, UUID.randomUUID()))
                .isInstanceOfSatisfying(QaFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(404));

        UUID generationId = fixture.persistGenerationForAnswer(accepted.answerVersionId());
        QaPorts.FrozenPath frozen = ports.readFrozenPath(generationId, sessionId,
                List.of(QaPorts.MessageRef.user(accepted.questionVersionId())));
        assertThat(frozen.orderedMessages()).hasSize(1);
        assertThat(frozen.orderedMessages().getFirst().text()).isEqualTo("原始问题");
        QaPorts.FrozenPath currentPath = ports.readCurrentPath(sessionId,
                List.of(QaPorts.MessageRef.user(accepted.questionVersionId()),
                        QaPorts.MessageRef.assistant(accepted.answerVersionId())));
        assertThat(currentPath.orderedMessages()).hasSize(2);
        assertThat(currentPath.orderedMessages().get(1).text()).isEqualTo("对外正文");

        var tx = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        Long nextSeq = tx.execute(status -> ports.nextStreamSeqInTx(sessionId));
        assertThat(nextSeq).isNotNull();
        assertThat(nextSeq).isEqualTo(2L);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT stream_seq FROM qa_session WHERE id = ?", Long.class, sessionId))
                .isEqualTo(2L);

        var statistics = fixture.context.getBean(jakarta.persistence.EntityManagerFactory.class)
                .unwrap(org.hibernate.SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        tx.executeWithoutResult(status -> {
            assertThat(ports.lockStagePath(sessionId, OWNER, accepted.questionVersionId(),
                    accepted.answerVersionId())).isTrue();
            assertThatThrownBy(() -> sessionRowLockableBySecondConnection(sessionId))
                    .isInstanceOfSatisfying(java.sql.SQLException.class,
                            failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
        });
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2L);
        assertThat(sessionRowLockableBySecondConnection(sessionId)).isTrue();

        QaPorts.LockedQa locked = tx.execute(status -> ports.lockForGeneration(sessionId,
                UUID.randomUUID(), accepted.answerVersionId()));
        assertThat(locked.historyRevision()).isEqualTo(2);
        assertThat(locked.activeAnswerId()).isEqualTo(accepted.answerVersionId());

        // A late completion must not overwrite the terminal answer.
        assertThatThrownBy(() -> ports.readFrozenPath(generationId, sessionId,
                List.of(QaPorts.MessageRef.user(UUID.randomUUID()))))
                .isInstanceOfSatisfying(QaFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("STALE"));

        // Archive and feedback binding share the session lock; archive commits first.
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "ATTACHMENT_EXPIRED");
        fixture.dependencies.validateEntered = new CountDownLatch(1);
        fixture.dependencies.validateRelease = new CountDownLatch(1);
        UUID feedbackId = UUID.randomUUID();
        fixture.authorizer.allow(feedbackId, OWNER);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Throwable> archive = pool.submit(() -> {
                try {
                    service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(UUID.randomUUID(), "ASK", "续作", null, new GenerationBase(accepted.answerVersionId(), "2"), null));
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertThat(fixture.dependencies.validateEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Throwable> bind = pool.submit(() -> {
                try {
                    fixture.bind(feedbackId, OWNER, "answer", accepted.answerVersionId());
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            Thread.sleep(200);
            fixture.dependencies.validateRelease.countDown();
            assertThat(archive.get(10, TimeUnit.SECONDS)).isInstanceOf(QaArchivedFailure.class);
            assertThat(bind.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(QaFailure.class,
                    failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
            assertThat(fixture.jdbc.queryForObject(
                    "SELECT count(*) FROM qa_feedback_evidence WHERE feedback_id = ?", Integer.class,
                    feedbackId)).isZero();
        } finally {
            pool.shutdownNow();
            fixture.dependencies.validateEntered = null;
            fixture.dependencies.validateRelease = null;
            fixture.dependencies.result = QaPorts.DependencyResult.valid();
        }
    }


    @Test
    void rejectsFeedbackBindingWhenMessageDeleteCommitsFirst() throws Exception {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "删除竞争", null, new GenerationBase(null, "0"), null));
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);
        UUID feedbackId = UUID.randomUUID();
        fixture.authorizer.allow(feedbackId, OWNER);
        String revision = String.valueOf(fixture.sessionRevision(sessionId));
        var tx = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        AtomicReference<Future<Throwable>> bind = new AtomicReference<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            tx.executeWithoutResult(status -> {
                fixture.context.getBean(QaRepository.class).findSessionForUpdate(sessionId)
                        .orElseThrow();
                bind.set(pool.submit(() -> {
                    try {
                        fixture.bind(feedbackId, OWNER, "answer", accepted.answerVersionId());
                        return null;
                    } catch (Throwable failure) {
                        return failure;
                    }
                }));
                try {
                    Thread.sleep(300);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                service.deleteMessage(OWNER, sessionId, accepted.questionVersionId(), revision);
            });
            assertThat(bind.get().get(10, TimeUnit.SECONDS))
                    .isInstanceOfSatisfying(QaFailure.class,
                            failure -> assertThat(failure.status()).isEqualTo(404));
            assertThat(fixture.jdbc.queryForObject(
                    "SELECT count(*) FROM qa_feedback_evidence WHERE feedback_id = ?", Integer.class,
                    feedbackId)).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void probesOutsideTransactionAndLocksSourcesBeforeSession() throws Exception {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        fixture.dependencies.lockEntered = new CountDownLatch(1);
        fixture.dependencies.lockRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<QaViews.GenerationAccepted> accepted = pool.submit(
                    () -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(UUID.randomUUID(), "ASK", "锁序检查", null, new GenerationBase(null, "0"), null)));
            assertThat(fixture.dependencies.lockEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(fixture.dependencies.probeInTransaction).isFalse();
            assertThat(fixture.dependencies.lockInTransaction).isTrue();
            assertThat(sessionRowLockableBySecondConnection(sessionId)).isTrue();
            fixture.dependencies.lockRelease.countDown();
            assertThat(accepted.get(10, TimeUnit.SECONDS).answerVersionId()).isNotNull();
            assertThat(fixture.dependencies.validateInTransaction).isTrue();
            assertThat(fixture.dependencies.validatedStamps).hasSize(1);
        } finally {
            fixture.dependencies.lockRelease.countDown();
            pool.shutdownNow();
            fixture.dependencies.lockEntered = null;
            fixture.dependencies.lockRelease = null;
        }
    }

    @Test
    void archivesInvalidAndRollsBackUnknownDependenciesChangedAfterProbe() throws Exception {
        QaSessionService service = fixture.service;
        fixture.dependencies.useJdbcState = true;
        QaViews.SessionSnapshot archivedSession = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID archivedId = archivedSession.sessionId();
        QaViews.GenerationAccepted seed = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                archivedId, new GenerationCommand(UUID.randomUUID(), "ASK", "资料依据种子", null, new GenerationBase(null, "0"), null));
        fixture.complete(archivedId, seed.answerVersionId(), "COMPLETED", null);
        int createdBefore = fixture.intake.createdFor(archivedId).size();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Throwable archivedFailure = runWithProbeChange(service, archivedId, seed,
                    new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "SOURCE_REPLACED"),
                    "资料换版后续作", pool);
            assertThat(archivedFailure).isInstanceOf(QaArchivedFailure.class);
            assertThat(fixture.dependencies.probeInTransaction).isFalse();
            assertThat(fixture.dependencies.lockInTransaction).isTrue();
            assertThat(fixture.dependencies.validateInTransaction).isTrue();
            QaViews.SessionSnapshot archived = service.getSession(OWNER, archivedId, null);
            assertThat(archived.archivedAt()).isNotNull();
            assertThat(archived.archiveReason()).isEqualTo("SOURCE_REPLACED");
            assertThat(sessionCount("qa_question_version", archivedId)).isEqualTo(1);
            assertThat(sessionCount("qa_answer_version", archivedId)).isEqualTo(1);
            assertThat(sessionCount("qa_question_activity", archivedId)).isEqualTo(1);
            assertThat(outboxCount(archivedId)).isEqualTo(1);
            assertThat(fixture.intake.createdFor(archivedId)).hasSize(createdBefore);

            fixture.jdbc.update("UPDATE qa_test_dependency_state SET state = 'VALID',"
                    + " reason = NULL WHERE singleton = true");
            QaViews.SessionSnapshot unknownSession = service.createSession(OWNER,
                    new CreateSessionCommand("DIRECT", null, null, null));
            UUID unknownId = unknownSession.sessionId();
            QaViews.GenerationAccepted unknownSeed = service.acceptGeneration(OWNER,
                    AccessLevel.STUDENT, unknownId, new GenerationCommand(UUID.randomUUID(), "ASK", "未知依赖种子", null, new GenerationBase(null, "0"), null));
            fixture.complete(unknownId, unknownSeed.answerVersionId(), "COMPLETED", null);
            int unknownCreated = fixture.intake.createdFor(unknownId).size();
            int unknownQuestions = sessionCount("qa_question_version", unknownId);
            int unknownAnswers = sessionCount("qa_answer_version", unknownId);
            int unknownActivities = sessionCount("qa_question_activity", unknownId);
            int unknownOutbox = outboxCount(unknownId);
            int unknownEvents = fixture.events.events().size();
            Throwable unknownFailure = runWithProbeChange(service, unknownId, unknownSeed,
                    new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE, null),
                    "未知依赖续作", pool);
            assertThat(unknownFailure).isInstanceOfSatisfying(QaFailure.class,
                    failure -> assertThat(failure.status()).isEqualTo(503));
            assertThat(service.getSession(OWNER, unknownId, null).archivedAt()).isNull();
            assertThat(sessionCount("qa_question_version", unknownId)).isEqualTo(unknownQuestions);
            assertThat(sessionCount("qa_answer_version", unknownId)).isEqualTo(unknownAnswers);
            assertThat(sessionCount("qa_question_activity", unknownId)).isEqualTo(unknownActivities);
            assertThat(outboxCount(unknownId)).isEqualTo(unknownOutbox);
            assertThat(fixture.events.events()).hasSize(unknownEvents);
            assertThat(fixture.intake.createdFor(unknownId)).hasSize(unknownCreated);
        } finally {
            pool.shutdownNow();
            fixture.dependencies.probeEntered = null;
            fixture.dependencies.probeRelease = null;
            fixture.dependencies.result = QaPorts.DependencyResult.valid();
            fixture.dependencies.useJdbcState = false;
            fixture.jdbc.update("UPDATE qa_test_dependency_state SET state = 'VALID',"
                    + " reason = NULL WHERE singleton = true");
        }
    }

    @Test
    void registersActivityOnceAndRollsBackWhenOutboxUnavailable() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        fixture.jdbc.update("UPDATE async_runtime_state SET gate_state = 'FENCED'");
        GenerationCommand ask = new GenerationCommand(UUID.randomUUID(), "ASK", "待投递问题", null, new GenerationBase(null, "0"), null);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                ask)).isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        assertThat(sessionCount("qa_question_version", sessionId)).isZero();
        assertThat(sessionCount("qa_answer_version", sessionId)).isZero();
        assertThat(sessionCount("qa_question_activity", sessionId)).isZero();
        assertThat(outboxCount(sessionId)).isZero();
        assertThat(fixture.intake.createdFor(sessionId)).isEmpty();
        assertThat(fixture.events.events()).isEmpty();
        QaViews.SessionSnapshot rolledBack = service.getSession(OWNER, sessionId, null);
        assertThat(rolledBack.messages()).isEmpty();
        assertThat(rolledBack.activeGeneration()).isNull();
        assertThat(rolledBack.historyRevision()).isEqualTo("0");

        fixture.jdbc.update("UPDATE async_runtime_state SET gate_state = 'OPEN'");
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, ask);
        assertThat(sessionCount("qa_question_activity", sessionId)).isEqualTo(1);
        assertThat(outboxCount(sessionId)).isEqualTo(1);
        UUID eventId = fixture.jdbc.queryForObject(
                "SELECT event_id FROM qa_question_activity WHERE session_id = ?", UUID.class,
                sessionId);
        Map<String, Object> outbox = fixture.jdbc.queryForMap(
                "SELECT destination, routing_key, event_or_task_id, payload_ref FROM async_outbox"
                        + " WHERE source_id = ?", sessionId);
        assertThat(outbox.get("destination")).isEqualTo(fixture.activityRoute.destination());
        assertThat(outbox.get("routing_key")).isEqualTo(fixture.activityRoute.expectedRoutingKey(eventId));
        assertThat(outbox.get("event_or_task_id")).isEqualTo(eventId);
        assertThat(outbox.get("payload_ref")).isEqualTo(eventId.toString());
        assertThat(fixture.activityRoute.routed).containsExactly(eventId);

        QaViews.GenerationAccepted replay = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, ask);
        assertThat(replay.answerVersionId()).isEqualTo(accepted.answerVersionId());
        assertThat(sessionCount("qa_question_activity", sessionId)).isEqualTo(1);
        assertThat(outboxCount(sessionId)).isEqualTo(1);
        assertThat(fixture.activityRoute.routed).containsExactly(eventId);
        assertThat(fixture.intake.createdFor(sessionId)).hasSize(1);
    }

    @Test
    void rollsBackAcceptanceWhenActivityRouteIsMissing() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        GenerationCommand ask = new GenerationCommand(UUID.randomUUID(), "ASK", "缺路由回滚", null, new GenerationBase(null, "0"), null);
        fixture.activityRoute.routeAvailable = false;
        try {
            assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                    ask)).isInstanceOfSatisfying(QaFailure.class, failure -> {
                        assertThat(failure.status()).isEqualTo(503);
                        assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
                    });
        } finally {
            fixture.activityRoute.routeAvailable = true;
        }
        assertThat(sessionCount("qa_question_version", sessionId)).isZero();
        assertThat(sessionCount("qa_answer_version", sessionId)).isZero();
        assertThat(sessionCount("qa_question_activity", sessionId)).isZero();
        assertThat(outboxCount(sessionId)).isZero();
        assertThat(fixture.intake.createdFor(sessionId)).isEmpty();
        assertThat(fixture.events.events()).isEmpty();
        QaViews.SessionSnapshot rolledBack = service.getSession(OWNER, sessionId, null);
        assertThat(rolledBack.messages()).isEmpty();
        assertThat(rolledBack.activeGeneration()).isNull();
        assertThat(rolledBack.historyRevision()).isEqualTo("0");
    }

    @Test
    void crossInstanceReplayCreatesOnlyOneActivityAndOutbox() {
        QaViews.SessionSnapshot session = fixture.service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        GenerationCommand ask = new GenerationCommand(UUID.randomUUID(), "ASK", "跨实例重放", null, new GenerationBase(null, "0"), null);
        QaViews.GenerationAccepted accepted = fixture.service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, ask);
        UUID eventId = fixture.jdbc.queryForObject(
                "SELECT event_id FROM qa_question_activity WHERE session_id = ?", UUID.class,
                sessionId);

        try (Fixture second = Fixture.open(fixture.dataSource, fixture.intake,
                fixture.activityRoute)) {
            QaViews.GenerationAccepted replay = second.service.acceptGeneration(OWNER,
                    AccessLevel.STUDENT, sessionId, ask);
            assertThat(replay.questionVersionId()).isEqualTo(accepted.questionVersionId());
            assertThat(replay.answerVersionId()).isEqualTo(accepted.answerVersionId());
        }

        assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
        assertThat(fixture.count("async_outbox")).isEqualTo(1);
        assertThat(fixture.intake.createdFor(sessionId)).hasSize(1);
        assertThat(fixture.activityRoute.routed).containsExactly(eventId);
        assertThat(fixture.jdbc.queryForObject("SELECT destination FROM async_outbox", String.class))
                .isEqualTo("project2.event");
        assertThat(fixture.jdbc.queryForObject("SELECT routing_key FROM async_outbox", String.class))
                .isEqualTo(fixture.activityRoute.expectedRoutingKey(eventId));
    }

    private Throwable runWithProbeChange(QaSessionService service, UUID sessionId,
            QaViews.GenerationAccepted seed, QaPorts.DependencyResult changedResult,
            String prompt, ExecutorService pool) throws Exception {
        fixture.dependencies.result = QaPorts.DependencyResult.valid();
        fixture.jdbc.update("UPDATE qa_test_dependency_state SET state = 'VALID',"
                + " reason = NULL WHERE singleton = true");
        fixture.dependencies.probeEntered = new CountDownLatch(1);
        fixture.dependencies.probeRelease = new CountDownLatch(1);
        try {
            Future<Throwable> acceptance = pool.submit(() -> {
                try {
                    service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(UUID.randomUUID(), "ASK", prompt, null, new GenerationBase(seed.answerVersionId(), String.valueOf(fixture.sessionRevision(sessionId))), null));
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertThat(fixture.dependencies.probeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            if (fixture.dependencies.useJdbcState) {
                setDependencyStateWithSecondConnection(changedResult);
            } else {
                fixture.dependencies.result = changedResult;
            }
            fixture.dependencies.probeRelease.countDown();
            return acceptance.get(10, TimeUnit.SECONDS);
        } finally {
            fixture.dependencies.probeEntered = null;
            fixture.dependencies.probeRelease = null;
        }
    }

    private void setDependencyStateWithSecondConnection(QaPorts.DependencyResult changed)
            throws Exception {
        try (Connection connection = fixture.dataSource.getConnection()) {
            connection.setAutoCommit(true);
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE qa_test_dependency_state SET state = ?, reason = ?"
                            + " WHERE singleton = true")) {
                statement.setString(1, changed.state().name());
                statement.setString(2, changed.reason());
                assertThat(statement.executeUpdate()).isEqualTo(1);
            }
        }
    }

    private boolean sessionRowLockableBySecondConnection(UUID sessionId) throws Exception {
        try (Connection connection = fixture.dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id FROM qa_session WHERE id = ? FOR UPDATE NOWAIT")) {
                statement.setObject(1, sessionId);
                try (ResultSet rows = statement.executeQuery()) {
                    boolean found = rows.next();
                    connection.rollback();
                    return found;
                }
            }
        }
    }

    private int sessionCount(String table, UUID sessionId) {
        Integer value = fixture.jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE session_id = ?", Integer.class,
                sessionId);
        return value == null ? 0 : value;
    }

    private int outboxCount(UUID sessionId) {
        Integer value = fixture.jdbc.queryForObject(
                "SELECT count(*) FROM async_outbox WHERE source_id = ?", Integer.class, sessionId);
        return value == null ? 0 : value;
    }

    @Test
    void rejectsConcurrentSameRequestWithDifferentPayload() throws Exception {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        UUID requestId = UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Object> left = pool.submit(() -> {
                start.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(requestId, "ASK", "并发负载一", null, new GenerationBase(null, "0"), null));
                } catch (Throwable failure) {
                    return failure;
                }
            });
            Future<Object> right = pool.submit(() -> {
                start.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(requestId, "ASK", "并发负载二", null, new GenerationBase(null, "0"), null));
                } catch (Throwable failure) {
                    return failure;
                }
            });
            start.countDown();
            List<Object> results = List.of(left.get(10, TimeUnit.SECONDS),
                    right.get(10, TimeUnit.SECONDS));
            assertThat(results).filteredOn(item -> item instanceof QaViews.GenerationAccepted)
                    .hasSize(1);
            QaFailure conflict = (QaFailure) results.stream()
                    .filter(item -> item instanceof QaFailure).findFirst().orElseThrow();
            assertThat(conflict.code()).isEqualTo("REQUEST_ID_REUSED");
            assertThat(sessionCount("qa_question_version", sessionId)).isEqualTo(1);
            assertThat(sessionCount("qa_question_activity", sessionId)).isEqualTo(1);
            assertThat(outboxCount(sessionId)).isEqualTo(1);
            assertThat(fixture.intake.createdFor(sessionId)).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsAcceptanceWhenMessageDeletionCommitsBeforeSessionLock() throws Exception {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "删除第一问", null, new GenerationBase(null, "0"), null));
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        long revision = fixture.sessionRevision(sessionId);
        int created = fixture.intake.createdFor(sessionId).size();
        int outboxBefore = outboxCount(sessionId);
        fixture.dependencies.probeEntered = new CountDownLatch(1);
        fixture.dependencies.probeRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Throwable> acceptance = pool.submit(() -> {
                try {
                    service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(UUID.randomUUID(), "ASK", "删除后追加", null, new GenerationBase(first.answerVersionId(), String.valueOf(revision)), null));
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertThat(fixture.dependencies.probeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            QaViews.SessionSnapshot deleted = service.deleteMessage(OWNER, sessionId,
                    first.questionVersionId(), String.valueOf(revision));
            assertThat(deleted.messages()).isEmpty();
            fixture.dependencies.probeRelease.countDown();
            assertThat(acceptance.get(10, TimeUnit.SECONDS))
                    .isInstanceOfSatisfying(QaFailure.class,
                            failure -> assertThat(failure.code()).isEqualTo("HISTORY_CHANGED"));
            assertThat(fixture.intake.createdFor(sessionId)).hasSize(created);
            assertThat(outboxCount(sessionId)).isEqualTo(outboxBefore);
            assertThat(fixture.intake.activeBySession).doesNotContainKey(sessionId);
            assertThat(service.getSession(OWNER, sessionId, null).activeGeneration()).isNull();
        } finally {
            pool.shutdownNow();
            fixture.dependencies.probeEntered = null;
            fixture.dependencies.probeRelease = null;
            fixture.dependencies.result = QaPorts.DependencyResult.valid();
        }
    }

    @Test
    void frozenPathUsesFrozenReaderValidatesSnapshotAndReadsExactContent() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "第一问", null, new GenerationBase(null, "0"), null));
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        String thinking = "不应进入下一轮的思考";
        String content = "  逐字正文\r\n[cite:3]\n\n```java\nint x = 1;\n```  ";
        fixture.content.putContent(first.answerVersionId(), thinking, content);
        UUID generation = fixture.persistGenerationForAnswer(first.answerVersionId());
        String revision = service.getSession(OWNER, sessionId, null).historyRevision();
        QaViews.GenerationAccepted second = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "第二问", null, new GenerationBase(first.answerVersionId(), revision), null));
        UUID generation2 = fixture.persistGenerationForAnswer(second.answerVersionId());
        List<QaPorts.MessageRef> refs = List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.assistant(first.answerVersionId()),
                QaPorts.MessageRef.user(second.questionVersionId()));

        QaPorts.FrozenPath history = ports.readFrozenPath(generation2, sessionId, refs);
        assertThat(history.orderedMessages()).hasSize(3);
        assertThat(history.orderedMessages().get(1).text()).isEqualTo(content);
        assertThat(history.orderedMessages().get(1).text()).doesNotContain(thinking);
        assertThat(history.effectiveQueryRewriteEnabled()).isFalse();

        fixture.jdbc.update("UPDATE qa_generation SET requested_query_rewrite_enabled = true,"
                + " effective_query_rewrite_enabled = true WHERE id = ?", generation2);
        QaPorts.FrozenPath rewrite = ports.readFrozenPath(generation2, sessionId, refs);
        assertThat(rewrite.requestedQueryRewriteEnabled()).isTrue();
        assertThat(rewrite.effectiveQueryRewriteEnabled()).isTrue();

        QaPorts.GenerationSnapshot valid = fixture.frozenReader.findFrozenGeneration(generation2)
                .orElseThrow();
        fixture.frozenReader.override(generation2, new QaPorts.GenerationSnapshot(valid.generationId(), valid.sessionId(), OTHER, valid.questionVersionId(), valid.answerVersionId(), valid.orderedRefs(), false, false));
        assertThatThrownBy(() -> ports.readFrozenPath(generation2, sessionId, refs))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        fixture.frozenReader.override(generation2, new QaPorts.GenerationSnapshot(UUID.randomUUID(), valid.sessionId(), valid.actorId(), valid.questionVersionId(), valid.answerVersionId(), valid.orderedRefs(), false, false));
        assertThatThrownBy(() -> ports.readFrozenPath(generation2, sessionId, refs))
                .isInstanceOf(QaFailure.class);
        fixture.frozenReader.override(generation2, new QaPorts.GenerationSnapshot(valid.generationId(), valid.sessionId(), valid.actorId(), valid.questionVersionId(), valid.answerVersionId(), List.of(QaPorts.MessageRef.user(second.questionVersionId())), false, false));
        assertThatThrownBy(() -> ports.readFrozenPath(generation2, sessionId, refs))
                .isInstanceOf(QaFailure.class);
        fixture.frozenReader.overrides.remove(generation2);
        assertThat(ports.readFrozenPath(generation, sessionId,
                List.of(QaPorts.MessageRef.user(first.questionVersionId()))).orderedMessages())
                .hasSize(1);
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId) {
        return citation(answerVersionId, UUID.randomUUID());
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId, UUID citationId) {
        return new QaPorts.CitationRecord(citationId, answerVersionId, UUID.fromString("00000000-0000-4000-8000-0000000000a1"), UUID.fromString("00000000-0000-4000-8000-0000000000a2"), UUID.fromString("00000000-0000-4000-8000-0000000000a3"), "数据结构", "ds.pdf", "示例课程", List.of(new QaPorts.Locator("PAGE/p=3", null, null)), "AVAILABLE", 1);
    }

    static final class Fixture implements AutoCloseable {
        final AnnotationConfigApplicationContext context;
        final JdbcTemplate jdbc;
        final QaSessionService service;
        final QaSessionPorts ports;
        final QaFeedbackService feedback;
        final QaTestDoubles.FakeSourceAccess sourceAccess;
        final QaTestDoubles.FakeAttachments attachments;
        final QaTestDoubles.FakeDependencyAccess dependencies;
        final QaTestDoubles.FakeGenerationIntake intake;
        final QaTestDoubles.FakeBudgetPrecheck budget;
        final QaTestDoubles.FakeContextMeter meter;
        final QaTestDoubles.FakeUsageProjection usage;
        final QaTestDoubles.FakeContentReader content;
        final QaTestDoubles.FakeEventPort events;
        final QaTestDoubles.FakeFrozenGenerationReader frozenReader;
        final QaTestDoubles.FakeFeedbackAuthorizer authorizer;
        final QaTestDoubles.FakeActivityRoute activityRoute;
        final PGSimpleDataSource dataSource;

        private Fixture(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
                QaSessionService service, QaSessionPorts ports, QaFeedbackService feedback,
                QaTestDoubles.FakeSourceAccess sourceAccess,
                QaTestDoubles.FakeAttachments attachments,
                QaTestDoubles.FakeDependencyAccess dependencies,
                QaTestDoubles.FakeGenerationIntake intake,
                QaTestDoubles.FakeBudgetPrecheck budget, QaTestDoubles.FakeContextMeter meter,
                QaTestDoubles.FakeUsageProjection usage, QaTestDoubles.FakeContentReader content,
                QaTestDoubles.FakeEventPort events,
                QaTestDoubles.FakeFrozenGenerationReader frozenReader,
                QaTestDoubles.FakeFeedbackAuthorizer authorizer,
                QaTestDoubles.FakeActivityRoute activityRoute, PGSimpleDataSource dataSource) {
            this.context = context;
            this.jdbc = jdbc;
            this.service = service;
            this.ports = ports;
            this.feedback = feedback;
            this.sourceAccess = sourceAccess;
            this.attachments = attachments;
            this.dependencies = dependencies;
            this.intake = intake;
            this.budget = budget;
            this.meter = meter;
            this.usage = usage;
            this.content = content;
            this.events = events;
            this.frozenReader = frozenReader;
            this.authorizer = authorizer;
            this.activityRoute = activityRoute;
            this.dataSource = dataSource;
        }

        static Fixture open(PGSimpleDataSource source) {
            return open(source, new QaTestDoubles.FakeGenerationIntake(),
                    new QaTestDoubles.FakeActivityRoute(2));
        }

        static Fixture open(PGSimpleDataSource source, QaTestDoubles.FakeGenerationIntake intake,
                QaTestDoubles.FakeActivityRoute activityRoute) {
            var jdbc = new JdbcTemplate(source);
            var sourceAccess = new QaTestDoubles.FakeSourceAccess();
            var attachments = new QaTestDoubles.FakeAttachments();
            var dependencies = new QaTestDoubles.FakeDependencyAccess();
            dependencies.jdbc = jdbc;
            var budget = new QaTestDoubles.FakeBudgetPrecheck();
            var meter = new QaTestDoubles.FakeContextMeter();
            var usage = new QaTestDoubles.FakeUsageProjection();
            var content = new QaTestDoubles.FakeContentReader();
            content.jdbc = jdbc;
            var events = new QaTestDoubles.FakeEventPort();
            var frozenReader = new QaTestDoubles.FakeFrozenGenerationReader();
            frozenReader.jdbc = jdbc;
            attachments.jdbc = jdbc;
            var authorizer = new QaTestDoubles.FakeFeedbackAuthorizer();
            var context = new AnnotationConfigApplicationContext();
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-it", Map.of(
                    "spring.flyway.enabled", "false",
                    "spring.jpa.hibernate.ddl-auto", "none",
                    "spring.jpa.open-in-view", "false")));
            context.registerBean(QaGenerationTopology.class, () -> new QaGenerationTopology(1));
            context.register(GenerationOutbox.class, QaTitleTasks.class);
            context.registerBean(java.time.Clock.class, java.time.Clock::systemUTC);
            context.registerBean(PGSimpleDataSource.class, () -> source);
            context.registerBean(QaPorts.SourceAccess.class, () -> sourceAccess);
            context.registerBean(QaPorts.Attachments.class, () -> attachments);
            context.registerBean(QaPorts.DependencyAccess.class, () -> dependencies);
            context.registerBean(QaTestDoubles.FakeGenerationIntake.class, () -> intake);
            context.registerBean(QaPorts.BudgetPrecheck.class, () -> budget);
            context.registerBean(QaPorts.ContextMeter.class, () -> meter);
            context.registerBean(QaPorts.UsageProjection.class, () -> usage);
            context.registerBean(QaPorts.ContentReader.class, () -> content);
            context.registerBean(QaPorts.QaEventPort.class, () -> events);
            context.registerBean(QaPorts.FrozenGenerationReader.class, () -> frozenReader);
            context.registerBean(QaPorts.FeedbackAuthorizer.class, () -> authorizer);
            context.registerBean(QaPorts.ActivityRouter.class, () -> activityRoute);
            context.registerBean(QaGenerationOptions.Policy.class,
                    () -> intake.optionsPolicy);
            context.register(JpaIntegrationConfiguration.class, QaRepository.class, QaSessionTitles.class,
                    QaSnapshotAssembler.class, QaGenerationService.class, QaSessionService.class, QaSessionPorts.class,
                    QaFeedbackService.class, QaActivityOutbox.class, QaActivityReader.class, JpaRuntimeStateStore.class,
                    PostgresOutboxNotification.class, JpaOutboxStore.class);
            context.refresh();
            var ports = context.getBean(QaSessionPorts.class);
            events.ports = ports;
            return new Fixture(context, jdbc, context.getBean(QaSessionService.class), ports, context.getBean(QaFeedbackService.class), sourceAccess, attachments, dependencies, intake, budget, meter, usage, content, events, frozenReader, authorizer, activityRoute, source);
        }

        QaPorts.EvidenceBinding bind(UUID feedbackId, UUID actorId, String targetType,
                UUID targetId) {
            return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .execute(status -> {
                        QaPorts.EvidenceBinding binding = feedback.bindInTx(feedbackId, actorId,
                                targetType, targetId);
                        persistFeedbackRow(feedbackId, actorId, targetType, targetId, binding);
                        return binding;
                    });
        }

        private void persistFeedbackRow(UUID feedbackId, UUID actorId, String targetType,
                UUID targetId, QaPorts.EvidenceBinding binding) {
            boolean citationTarget = "citation".equalsIgnoreCase(targetType);
            String type = citationTarget ? "CITATION" : "ANSWER";
            String feedbackType = citationTarget ? "CITATION_ISSUE" : "ANSWER_ERROR";
            String fingerprint = digest(feedbackId + ":" + binding.fingerprint());
            jdbc.update("""
                    INSERT INTO public.feedback
                        (feedback_id, submitter_id, target_type, target_id, target_label,
                         feedback_type, feedback_description, feedback_stage, feedback_revision,
                         evidence_fingerprint, submitted_at, updated_at,
                         initial_transfer_reason,
                         qa_question_version_id, qa_answer_version_id, qa_citation_ids,
                         qa_material_ids)
                    VALUES (?, ?, ?, ?, 'QA测试', ?, '测试反馈', 'PENDING', 1, ?, now(), now(),
                            '测试创建', ?, ?, CAST(? AS uuid[]), CAST(? AS uuid[]))
                    """, feedbackId, actorId, type,
                    citationTarget ? targetId : binding.answerVersionId(), feedbackType, fingerprint,
                    binding.questionVersionId(), binding.answerVersionId(), uuidArray(binding.citationIds()),
                    uuidArray(binding.relatedMaterialIds()));
        }

        private static String uuidArray(List<UUID> ids) {
            return ids.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",",
                    "{", "}"));
        }

        private static String digest(String value) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest
                        .getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException(failure);
            }
        }

        void complete(UUID sessionId, UUID answerVersionId, String state, String failureCode) {
            QaPorts.GenerationHandle handle = intake.byRequest.values().stream()
                    .filter(item -> item.answerVersionId().equals(answerVersionId))
                    .findFirst().orElseThrow();
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            persistGenerationForAnswer(answerVersionId);
            tx.executeWithoutResult(status -> ports.completeInTx(handle.generationId(),
                    answerVersionId, state, failureCode, Instant.now()));
            intake.finish(sessionId);
        }

        UUID persistGenerationForAnswer(UUID answerVersionId) {
            QaPorts.NewGeneration generation = intake.created.stream()
                    .filter(item -> item.answerVersionId().equals(answerVersionId))
                    .reduce((first, second) -> second).orElseThrow();
            persistGeneration(generation);
            return generation.generationId();
        }

        void persistGeneration(QaPorts.NewGeneration generation) {
            Instant acceptedAt = Instant.now();
            QaGenerationOptions.Resolved options = intake.findResolvedByGeneration(
                    generation.generationId()).orElseThrow();
            QaGenerationOptions.ThinkingLevel requestedLevel = options.requested().thinkingLevel();
            jdbc.update("""
                    INSERT INTO public.qa_generation
                        (id, session_id, question_version_id, answer_version_id, actor_id, access_level,
                         request_id, payload_hash, state, stage, generation_deadline, accepted_at, ended_at,
                         requested_query_rewrite_enabled, requested_thinking_level,
                         effective_query_rewrite_enabled, effective_thinking_level, options_version,
                         options_fingerprint)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'COMPLETED', 'TERMINAL', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO NOTHING
                    """, generation.generationId(), generation.sessionId(), generation.questionVersionId(),
                    generation.answerVersionId(), generation.actorId(), generation.accessLevel().name(),
                    generation.requestId(), generation.payloadHash(),
                    java.sql.Timestamp.from(generation.deadline()), java.sql.Timestamp.from(acceptedAt),
                    java.sql.Timestamp.from(acceptedAt), options.requested().queryRewriteEnabled(),
                    requestedLevel == null ? null : requestedLevel.name(),
                    options.effective().queryRewriteEnabled(), options.effective().thinkingLevel(),
                    options.version(), options.fingerprint());
            int ordinal = 0;
            for (QaPorts.MessageRef ref : generation.orderedContext()) {
                jdbc.update("""
                        INSERT INTO public.qa_generation_context
                            (session_id, generation_id, ordinal, question_version_id, answer_version_id)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (generation_id, ordinal) DO NOTHING
                        """, generation.sessionId(), generation.generationId(), ordinal++,
                        "USER".equals(ref.role()) ? ref.versionId() : null,
                        "ASSISTANT".equals(ref.role()) ? ref.versionId() : null);
            }
        }

        long sessionRevision(UUID sessionId) {
            Long revision = jdbc.queryForObject(
                    "SELECT history_revision FROM qa_session WHERE id = ?", Long.class, sessionId);
            return revision == null ? 0 : revision;
        }

        int count(String table) {
            Integer value = jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
            return value == null ? 0 : value;
        }

        @Override
        public void close() {
            context.close();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.qa",
            "io.github.iy88.project2.postgresql"})
    static class JpaIntegrationConfiguration {
    }

    record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"), required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
