package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;

import java.io.IOException;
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
        GenerationCommand ask = new GenerationCommand(requestId, "ASK", "并发提问", null,
                new GenerationBase(null, "0"), null);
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

            fixture.complete(sessionId, one.answerVersionId(), "COMPLETED", null);
            UUID secondRequest = UUID.randomUUID();
            UUID thirdRequest = UUID.randomUUID();
            CountDownLatch competing = new CountDownLatch(1);
            Future<Object> left = pool.submit(() -> {
                competing.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(secondRequest, "ASK", "竞争一", null,
                                    new GenerationBase(one.answerVersionId(), "2"), null));
                } catch (RuntimeException failure) {
                    return failure;
                }
            });
            Future<Object> right = pool.submit(() -> {
                competing.await();
                try {
                    return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(thirdRequest, "ASK", "竞争二", null,
                                    new GenerationBase(one.answerVersionId(), "2"), null));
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
                sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "原始问题", null,
                        new GenerationBase(null, "0"), null));
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);
        UUID thinking = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        fixture.content.put(accepted.answerVersionId(),
                List.of(new QaPorts.AnswerPart(thinking, QaPorts.PartKind.REASONING_SUMMARY,
                                "内部思考", List.of()),
                        new QaPorts.AnswerPart(partId, QaPorts.PartKind.GENERAL, "对外正文",
                                List.of())),
                List.of());

        QaPorts.AccessStamp stamp = ports.authorizeSubscription(OWNER, sessionId, UUID.randomUUID());
        assertThat(stamp.ownerId()).isEqualTo(OWNER);
        assertThat(stamp.historyRevision()).isEqualTo(2);
        assertThatThrownBy(() -> ports.authorizeSubscription(OTHER, sessionId, UUID.randomUUID()))
                .isInstanceOfSatisfying(QaFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(404));

        QaPorts.FrozenPath frozen = ports.readFrozenPath(UUID.randomUUID(), sessionId,
                List.of(QaPorts.MessageRef.user(accepted.questionVersionId()),
                        QaPorts.MessageRef.assistant(accepted.answerVersionId())));
        assertThat(frozen.orderedMessages()).hasSize(2);
        assertThat(frozen.orderedMessages().getFirst().text()).isEqualTo("原始问题");
        assertThat(frozen.orderedMessages().get(1).text()).isEqualTo("对外正文");

        var tx = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        Long nextSeq = tx.execute(status -> ports.nextStreamSeqInTx(sessionId));
        assertThat(nextSeq).isNotNull();
        assertThat(nextSeq).isEqualTo(2L);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT stream_seq FROM qa_session WHERE id = ?", Long.class, sessionId))
                .isEqualTo(2L);

        QaPorts.LockedQa locked = tx.execute(status -> ports.lockForGeneration(sessionId,
                UUID.randomUUID(), accepted.answerVersionId()));
        assertThat(locked.historyRevision()).isEqualTo(2);
        assertThat(locked.activeAnswerId()).isEqualTo(accepted.answerVersionId());

        // A late completion must not overwrite the terminal answer.
        assertThatThrownBy(() -> ports.readFrozenPath(UUID.randomUUID(), sessionId,
                List.of(QaPorts.MessageRef.user(UUID.randomUUID()))))
                .isInstanceOfSatisfying(QaFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("STALE"));

        // Archive and feedback binding share the session lock; archive commits first.
        fixture.dependencies.result = new QaPorts.DependencyResult(
                QaPorts.DependencyState.INVALID, "ATTACHMENT_EXPIRED");
        fixture.dependencies.entered = new CountDownLatch(1);
        fixture.dependencies.release = new CountDownLatch(1);
        UUID feedbackId = UUID.randomUUID();
        fixture.authorizer.allow(feedbackId, OWNER);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Throwable> archive = pool.submit(() -> {
                try {
                    service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                            new GenerationCommand(UUID.randomUUID(), "ASK", "续作", null,
                                    new GenerationBase(accepted.answerVersionId(), "2"), null));
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertThat(fixture.dependencies.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Throwable> bind = pool.submit(() -> {
                try {
                    fixture.bind(feedbackId, OWNER, "answer", accepted.answerVersionId());
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            Thread.sleep(200);
            fixture.dependencies.release.countDown();
            assertThat(archive.get(10, TimeUnit.SECONDS)).isInstanceOf(QaArchivedFailure.class);
            assertThat(bind.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(QaFailure.class,
                    failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
            assertThat(fixture.jdbc.queryForObject(
                    "SELECT count(*) FROM qa_feedback_evidence WHERE feedback_id = ?", Integer.class,
                    feedbackId)).isZero();
        } finally {
            pool.shutdownNow();
            fixture.dependencies.entered = null;
            fixture.dependencies.release = null;
            fixture.dependencies.result = QaPorts.DependencyResult.valid();
        }
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId) {
        return citation(answerVersionId, UUID.randomUUID());
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId, UUID citationId) {
        return new QaPorts.CitationRecord(citationId, answerVersionId,
                UUID.fromString("00000000-0000-4000-8000-0000000000a1"),
                UUID.fromString("00000000-0000-4000-8000-0000000000a2"),
                UUID.fromString("00000000-0000-4000-8000-0000000000a3"), "数据结构", "ds.pdf",
                "示例课程", List.of(new QaPorts.Locator("PAGE/p=3", null, null)), "AVAILABLE");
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
        final QaTestDoubles.FakeFeedbackAuthorizer authorizer;

        private Fixture(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
                QaSessionService service, QaSessionPorts ports, QaFeedbackService feedback,
                QaTestDoubles.FakeSourceAccess sourceAccess,
                QaTestDoubles.FakeAttachments attachments,
                QaTestDoubles.FakeDependencyAccess dependencies,
                QaTestDoubles.FakeGenerationIntake intake,
                QaTestDoubles.FakeBudgetPrecheck budget, QaTestDoubles.FakeContextMeter meter,
                QaTestDoubles.FakeUsageProjection usage, QaTestDoubles.FakeContentReader content,
                QaTestDoubles.FakeEventPort events,
                QaTestDoubles.FakeFeedbackAuthorizer authorizer) {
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
            this.authorizer = authorizer;
        }

        static Fixture open(PGSimpleDataSource source) {
            var sourceAccess = new QaTestDoubles.FakeSourceAccess();
            var attachments = new QaTestDoubles.FakeAttachments();
            var dependencies = new QaTestDoubles.FakeDependencyAccess();
            var intake = new QaTestDoubles.FakeGenerationIntake();
            var budget = new QaTestDoubles.FakeBudgetPrecheck();
            var meter = new QaTestDoubles.FakeContextMeter();
            var usage = new QaTestDoubles.FakeUsageProjection();
            var content = new QaTestDoubles.FakeContentReader();
            var events = new QaTestDoubles.FakeEventPort();
            var authorizer = new QaTestDoubles.FakeFeedbackAuthorizer();
            var context = new AnnotationConfigApplicationContext();
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-it", Map.of(
                    "spring.flyway.enabled", "false",
                    "spring.jpa.hibernate.ddl-auto", "none",
                    "spring.jpa.open-in-view", "false")));
            context.registerBean(PGSimpleDataSource.class, () -> source);
            context.registerBean(QaPorts.SourceAccess.class, () -> sourceAccess);
            context.registerBean(QaPorts.Attachments.class, () -> attachments);
            context.registerBean(QaPorts.DependencyAccess.class, () -> dependencies);
            context.registerBean(QaPorts.GenerationIntake.class, () -> intake);
            context.registerBean(QaPorts.BudgetPrecheck.class, () -> budget);
            context.registerBean(QaPorts.ContextMeter.class, () -> meter);
            context.registerBean(QaPorts.UsageProjection.class, () -> usage);
            context.registerBean(QaPorts.ContentReader.class, () -> content);
            context.registerBean(QaPorts.QaEventPort.class, () -> events);
            context.registerBean(QaPorts.FeedbackAuthorizer.class, () -> authorizer);
            context.register(JpaIntegrationConfiguration.class, QaRepository.class,
                    QaSnapshotAssembler.class, QaGenerationService.class, QaSessionService.class, QaSessionPorts.class,
                    QaFeedbackService.class, QaActivityOutbox.class, JpaRuntimeStateStore.class,
                    PostgresOutboxNotification.class, JpaOutboxStore.class);
            context.refresh();
            var ports = context.getBean(QaSessionPorts.class);
            events.ports = ports;
            return new Fixture(context, new JdbcTemplate(source), context.getBean(QaSessionService.class),
                    ports, context.getBean(QaFeedbackService.class), sourceAccess, attachments,
                    dependencies, intake, budget, meter, usage, content, events, authorizer);
        }

        QaPorts.EvidenceBinding bind(UUID feedbackId, UUID actorId, String targetType,
                UUID targetId) {
            return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                    .execute(status -> feedback.bindInTx(feedbackId, actorId, targetType, targetId));
        }

        void complete(UUID sessionId, UUID answerVersionId, String state, String failureCode) {
            QaPorts.GenerationHandle handle = intake.byRequest.values().stream()
                    .filter(item -> item.answerVersionId().equals(answerVersionId))
                    .findFirst().orElseThrow();
            var tx = new TransactionTemplate(
                    context.getBean(PlatformTransactionManager.class));
            tx.executeWithoutResult(status -> ports.completeInTx(handle.generationId(),
                    answerVersionId, state, failureCode, Instant.now()));
            intake.finish(sessionId);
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

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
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
