package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentLifecycle;
import io.github.iy88.project2.qa.attachment.QaAttachmentPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import io.github.iy88.project2.qa.attachment.QaAttachmentTasks;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Two PostgreSQL connections exercise the attachment/session lock order and durable cleanup. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaSessionAttachmentConcurrencyIT {
    private static final UUID OWNER = UUID.randomUUID();
    private static final byte[] CONTENT = "QA attachment concurrency".getBytes(StandardCharsets.UTF_8);

    private final ExecutorService competitor = Executors.newSingleThreadExecutor();
    private JdbcTemplate adminJdbc;
    private JdbcTemplate jdbc;
    private String database;
    private AnnotationConfigApplicationContext context;
    private TransactionTemplate transactions;
    private QaSessionService sessions;
    private QaAttachmentService attachments;
    private UUID sessionId;
    private String checksum;
    private QaTestDoubles.FakeDependencyAccess dependencies;

    @BeforeEach
    void setUp() throws Exception {
        var admin = QaPersistenceIT.AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        database = "sk_qa_session_attachment_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
        Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'qa-attachment-it')
                """, UUID.randomUUID());

        checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CONTENT));
        Instant now = Instant.now().minusSeconds(1);
        QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
        when(storage.allocateKey(any())).thenAnswer(call -> "qa/attachment/original/" + call.getArgument(0));
        when(storage.signPut(any(), any(), anyLong(), any())).thenReturn(
                new QaAttachmentStorage.SignedUpload("https://oss.example.test/upload", Map.of()));
        when(storage.inspect(any(), anyLong())).thenReturn(Optional.of(new QaAttachmentStorage.ObjectStat(
                CONTENT.length, "text/plain", checksum, CONTENT, now, CONTENT)));

        var events = new QaTestDoubles.FakeEventPort();
        dependencies = new QaTestDoubles.FakeDependencyAccess();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-session-attachment-it",
                Map.of("spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false")));
        context.registerBean(QaGenerationTopology.class, () -> new QaGenerationTopology(1));
        context.register(GenerationOutbox.class, QaTitleTasks.class);
        context.register(QaSessionTitles.class);
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, () -> Clock.fixed(now, ZoneOffset.UTC));
        context.registerBean(QaAttachmentStorage.class, () -> storage);
        context.registerBean(QaPorts.QaEventPort.class, () -> events);
        context.registerBean(QaPorts.DependencyAccess.class, () -> dependencies);
        context.registerBean(QaTestDoubles.FakeGenerationIntake.class, () -> new QaTestDoubles.FakeGenerationIntake());
        context.registerBean(QaGenerationOptions.Policy.class, QaGenerationOptions.Policy::dashScopeVerified);
        context.registerBean(QaPorts.ContentReader.class, QaTestDoubles.FakeContentReader::new);
        context.registerBean(QaPorts.ContextMeter.class, QaTestDoubles.FakeContextMeter::new);
        context.registerBean(QaPorts.UsageProjection.class, QaTestDoubles.FakeUsageProjection::new);
        context.registerBean(QaPorts.FrozenGenerationReader.class, QaTestDoubles.FakeFrozenGenerationReader::new);
        context.register(QaPersistenceIT.JpaIntegrationConfiguration.class, QaRepository.class,
                QaSessionService.class, QaGenerationService.class, QaSessionPorts.class,
                QaSnapshotAssembler.class, QaSessionAttachmentGuard.class, QaAttachmentService.class,
                QaAttachmentLifecycle.class, QaAttachmentPorts.class, QaAttachmentTasks.class, JpaRuntimeStateStore.class,
                PostgresOutboxNotification.class, JpaOutboxStore.class);
        context.refresh();
        transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        sessions = context.getBean(QaSessionService.class);
        attachments = context.getBean(QaAttachmentService.class);
        events.ports = context.getBean(QaSessionPorts.class);
        sessionId = sessions.createSession(OWNER,
                new QaSessionService.CreateSessionCommand("DIRECT", null, null, null)).sessionId();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        competitor.shutdownNow();
        competitor.awaitTermination(10, TimeUnit.SECONDS);
        if (context != null) {
            context.close();
        }
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void generationTreatsUnknownUnconfirmedAndForeignAttachmentsAsInvisible() {
        UUID pending = attachments.beginUpload(OWNER, sessionId, uploadRequest()).uploadId();
        UUID otherActor = UUID.randomUUID();
        UUID otherSession = sessions.createSession(otherActor,
                new QaSessionService.CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID otherUpload = attachments.beginUpload(otherActor, otherSession, uploadRequest()).uploadId();
        UUID foreign = attachments.confirmUpload(otherActor, otherSession, otherUpload).attachmentId();
        int cleanupIntents = jdbc.queryForObject("SELECT count(*) FROM async_outbox", Integer.class);

        for (UUID id : List.of(UUID.randomUUID(), pending, foreign)) {
            var command = new QaSessionService.GenerationCommand(UUID.randomUUID(), "ASK", "Question",
                    List.of(id), new QaSessionService.GenerationBase(null, "0"), null);
            assertThatThrownBy(() -> sessions.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command))
                    .isInstanceOfSatisfying(QaAttachmentFailure.class, failure -> {
                        assertThat(failure.statusCode()).isEqualTo(404);
                        assertThat(failure.code()).isEqualTo("QA_NOT_FOUND");
                    });
        }

        QaViews.SessionSnapshot unchanged = sessions.getSession(OWNER, sessionId, null);
        assertThat(unchanged.archivedAt()).isNull();
        assertThat(unchanged.historyRevision()).isEqualTo("0");
        assertThat(unchanged.messages()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM qa_generation", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM async_outbox", Integer.class)).isEqualTo(cleanupIntents);
    }

    @Test
    void issuingAndConfirmingFirstLeavesBothUploadsCoveredByDeletion() throws Exception {
        var request = uploadRequest();
        UUID toConfirm = attachments.beginUpload(OWNER, sessionId, request).uploadId();
        var winners = transactions.execute(status -> {
            UUID unconfirmedId = attachments.beginUpload(OWNER, sessionId, uploadRequest()).uploadId();
            assertThat(attachments.beginUpload(OWNER, sessionId, request).uploadId()).isEqualTo(toConfirm);
            UUID confirmedId = attachments.confirmUpload(OWNER, sessionId, toConfirm).attachmentId();
            var deletion = blockedCompetitor(() -> sessions.deleteSession(OWNER, sessionId));
            return new BeforeDeletion(unconfirmedId, confirmedId, deletion);
        });

        assertThat(winners.deletion().get(10, TimeUnit.SECONDS).confirmation()).isEqualTo("CONFIRMED");
        assertRevokedUpload(winners.uploadId());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM qa_attachment a JOIN qa_session s ON s.id = a.session_id
                JOIN async_outbox o ON o.payload_ref = ? AND o.available_at = s.deleted_at
                WHERE a.id = ? AND a.revoked AND a.expires_at IS NULL
                """, Integer.class, "attachment:" + winners.attachmentId(), winners.attachmentId())).isEqualTo(1);
        for (UUID uploadId : new UUID[] {winners.uploadId(), toConfirm}) {
            assertThatThrownBy(() -> attachments.confirmUpload(OWNER, sessionId, uploadId))
                    .isInstanceOfSatisfying(QaAttachmentFailure.class,
                            failure -> assertThat(failure.statusCode()).isEqualTo(404));
        }
    }

    @Test
    void deletionFirstRejectsConfirmationAlreadyWaitingOnTheSession() {
        UUID uploadId = attachments.beginUpload(OWNER, sessionId, uploadRequest()).uploadId();
        var confirmation = transactions.execute(status -> {
            sessions.deleteSession(OWNER, sessionId);
            return blockedCompetitor(() -> attachments.confirmUpload(OWNER, sessionId, uploadId));
        });

        assertAttachmentFailure(confirmation, 404);
        assertRevokedUpload(uploadId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM qa_attachment", Integer.class)).isZero();
    }

    @Test
    void deletionFirstRejectsIssuanceAlreadyWaitingOnTheSession() {
        var issuance = transactions.execute(status -> {
            sessions.deleteSession(OWNER, sessionId);
            return blockedCompetitor(() -> attachments.beginUpload(OWNER, sessionId, uploadRequest()));
        });

        assertAttachmentFailure(issuance, 404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM qa_attachment_upload", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM async_outbox", Integer.class)).isZero();
    }

    @Test
    void archiveFirstRejectsIssuanceAlreadyWaitingOnTheSession() {
        dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "DEPENDENCY_MISSING");
        var issuance = transactions.execute(status -> {
            var command = new QaSessionService.GenerationCommand(UUID.randomUUID(), "ASK", "Question",
                    null, new QaSessionService.GenerationBase(null, "0"), null);
            assertThatThrownBy(() -> sessions.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command))
                    .isInstanceOf(QaArchivedFailure.class);
            return blockedCompetitor(() -> attachments.beginUpload(OWNER, sessionId, uploadRequest()));
        });

        assertThatThrownBy(() -> issuance.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(
                ExecutionException.class, failure -> assertThat(failure.getCause()).isInstanceOfSatisfying(
                        QaAttachmentFailure.class, rejected -> assertThat(rejected.code()).isEqualTo("SESSION_ARCHIVED")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM qa_attachment_upload", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT archive_reason FROM qa_session WHERE id = ?", String.class,
                sessionId)).isEqualTo("DEPENDENCY_MISSING");
    }

    private QaAttachmentService.BeginUpload uploadRequest() {
        var file = new QaAttachmentService.FileSpec("text/plain", CONTENT.length, "SHA-256", checksum);
        return new QaAttachmentService.BeginUpload(UUID.randomUUID(), "notes.txt", file);
    }

    private void assertRevokedUpload(UUID uploadId) {
        assertThat(jdbc.queryForObject("""
                SELECT o.object_state FROM qa_attachment_upload u JOIN qa_attachment_object o ON u.object_id = o.id
                WHERE u.id = ? AND u.confirmed_attachment_id IS NULL
                """, String.class, uploadId)).isEqualTo("CLEANUP_PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM async_outbox WHERE payload_ref = ?",
                Integer.class, "upload:" + uploadId)).isEqualTo(2);
    }

    private static void assertAttachmentFailure(Future<?> contender, int statusCode) {
        assertThatThrownBy(() -> contender.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(
                ExecutionException.class, failure -> assertThat(failure.getCause()).isInstanceOfSatisfying(
                        QaAttachmentFailure.class, rejected -> assertThat(rejected.statusCode()).isEqualTo(statusCode)));
    }

    private <T> Future<T> blockedCompetitor(Supplier<T> operation) {
        var pid = new CompletableFuture<Integer>();
        Future<T> future = competitor.submit(() -> transactions.execute(status -> {
            pid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
            return operation.get();
        }));
        try {
            int backend = pid.get(5, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!future.isDone() && System.nanoTime() < deadline) {
                if (Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))", Boolean.class, backend))) {
                    return future;
                }
                Thread.sleep(10);
            }
            throw new AssertionError("The second PostgreSQL connection did not wait for the first");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new AssertionError(failure);
        }
    }

    private record BeforeDeletion(UUID uploadId, UUID attachmentId,
            Future<QaSessionService.SessionDeletion> deletion) { }
}
