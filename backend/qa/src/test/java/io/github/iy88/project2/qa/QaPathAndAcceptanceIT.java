package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;
import io.github.iy88.project2.qa.rag.PathContextMeter;
import io.github.iy88.project2.qa.rag.RagPipeline;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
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
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** PostgreSQL regressions for path separation, attachment revoke atomicity, preflight and options. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaPathAndAcceptanceIT {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-0000000000d1");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-0000000000d2");

    private JdbcTemplate adminJdbc;
    private String database;
    private QaPersistenceIT.Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.dbInitEnvFile")))) {
            properties.load(reader);
        }
        String url = properties.getProperty("DATABASE_URL");
        var adminSource = new PGSimpleDataSource();
        adminSource.setUrl(url);
        adminSource.setUser(properties.getProperty("DATABASE_USERNAME"));
        adminSource.setPassword(properties.getProperty("DATABASE_PASSWORD"));
        adminJdbc = new JdbcTemplate(adminSource);
        database = "sk_i03_path_it_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc.execute("CREATE DATABASE " + database);
        var source = new PGSimpleDataSource();
        source.setUrl(url.substring(0, url.lastIndexOf('/') + 1) + database);
        source.setUser(properties.getProperty("DATABASE_USERNAME"));
        source.setPassword(properties.getProperty("DATABASE_PASSWORD"));
        assertThat(Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted).isPositive();
        new JdbcTemplate(source).update("""
                INSERT INTO public.async_runtime_state
                    (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'qa-it')
                """, UUID.randomUUID());
        fixture = QaPersistenceIT.Fixture.open(source);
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
    void snapshotReadsStayConstantAsTheBranchGrowsAndListReadsDoNotFollowPageSize() {
        var stats = fixture.context.getBean(jakarta.persistence.EntityManagerFactory.class)
                .unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        var service = fixture.service;
        var start = new CreateSessionCommand("DIRECT", null, null, null);
        UUID session = service.createSession(OWNER, start).sessionId();
        UUID tail = null;
        String revision = "0";
        long firstCount = 0;
        for (int turn = 1; turn <= 6; turn++) {
            var accepted = ask(service, session, "问题" + turn, tail, revision, UUID.randomUUID(), null);
            tail = accepted.answerVersionId();
            fixture.complete(session, tail, "COMPLETED", null);
            fixture.content.put(tail, null, "答案" + turn, List.of());
            stats.clear();
            var snapshot = service.getSession(OWNER, session, null);
            assertThat(snapshot.messages()).hasSize(2 * turn);
            revision = snapshot.historyRevision();
            if (turn == 1) {
                firstCount = stats.getPrepareStatementCount();
                assertThat(firstCount).isPositive();
            } else {
                assertThat(stats.getPrepareStatementCount()).isEqualTo(firstCount);
            }
        }
        var second = service.createSession(OWNER, start).sessionId();
        ask(service, second, "正在处理", null, "0", UUID.randomUUID(), null);
        stats.clear();
        var page = service.listSessions(OWNER, 1, 10);
        assertThat(page.items()).hasSize(2);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
    }

    @Test
    void frozenPathMatchesRealGenerationAndCurrentPathValidatesBranch() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID emptySession = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        assertThat(ports.readCurrentPath(emptySession, List.of()).orderedMessages()).isEmpty();

        QaViews.GenerationAccepted ask1 = ask(service, emptySession, "第一问", null, "0", UUID.randomUUID(),
                null);
        assertThat(ask1.generationOptions().requested().thinkingLevel()).isNull();
        assertThat(ask1.generationOptions().effective().thinkingLevel()).isEqualTo("MEDIUM");
        assertThat(ask1.generationOptions().effective().queryRewriteEnabled()).isFalse();
        fixture.complete(emptySession, ask1.answerVersionId(), "COMPLETED", null);
        fixture.content.put(ask1.answerVersionId(), null, "答案一", List.of());
        UUID gen1 = fixture.persistGenerationForAnswer(ask1.answerVersionId());
        String revision = service.getSession(OWNER, emptySession, null).historyRevision();
        QaViews.GenerationAccepted ask2 = ask(service, emptySession, "第二问", ask1.answerVersionId(), revision,
                UUID.randomUUID(), null);

        QaPorts.FrozenPath frozen1 = ports.readFrozenPath(gen1, emptySession,
                List.of(QaPorts.MessageRef.user(ask1.questionVersionId())));
        assertThat(frozen1.orderedMessages()).singleElement().extracting(QaPorts.FrozenMessage::text)
                .isEqualTo("第一问");

        // Current path includes completed answers while frozen context of gen1 stops before ask1 answer.
        QaPorts.FrozenPath current = ports.readCurrentPath(emptySession, List.of(
                QaPorts.MessageRef.user(ask1.questionVersionId()),
                QaPorts.MessageRef.assistant(ask1.answerVersionId())));
        assertThat(current.orderedMessages()).hasSize(2);
        assertThat(current.orderedMessages().get(1).text()).isEqualTo("答案一");
        assertThatThrownBy(() -> ports.readCurrentPath(emptySession, List.of(
                QaPorts.MessageRef.assistant(ask1.answerVersionId()))))
                .isInstanceOf(QaFailure.class);
        assertThat(ports.readCurrentPath(emptySession, List.of(
                QaPorts.MessageRef.user(ask1.questionVersionId()),
                QaPorts.MessageRef.assistant(ask1.answerVersionId()),
                QaPorts.MessageRef.user(ask2.questionVersionId()))).orderedMessages()).hasSize(3);
    }

    @Test
    void frozenPathRejectsWrongGenerationNullAndMismatchedRefs() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID sessionId = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        QaViews.GenerationAccepted first = ask(service, sessionId, "问题甲", null, "0", UUID.randomUUID(), null);
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        UUID gen1 = fixture.persistGenerationForAnswer(first.answerVersionId());
        String revision = service.getSession(OWNER, sessionId, null).historyRevision();
        QaViews.GenerationAccepted second = ask(service, sessionId, "问题乙", first.answerVersionId(), revision,
                UUID.randomUUID(), null);
        UUID gen2 = fixture.persistGenerationForAnswer(second.answerVersionId());

        assertThatThrownBy(() -> ports.readFrozenPath(null, sessionId,
                List.of(QaPorts.MessageRef.user(first.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
        assertThatThrownBy(() -> ports.readFrozenPath(UUID.randomUUID(), sessionId,
                List.of(QaPorts.MessageRef.user(first.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
        assertThatThrownBy(() -> ports.readFrozenPath(gen1, sessionId, List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.user(second.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
        // gen1 fixed context is [user(q1)], not gen2 context [user(q1), assistant(a1), user(q2)].
        assertThatThrownBy(() -> ports.readFrozenPath(gen1, sessionId, List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.assistant(first.answerVersionId()),
                QaPorts.MessageRef.user(second.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
        assertThat(ports.readFrozenPath(gen2, sessionId, List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.assistant(first.answerVersionId()),
                QaPorts.MessageRef.user(second.questionVersionId()))).orderedMessages()).hasSize(3);
        assertThatThrownBy(() -> ports.readFrozenPath(gen1, UUID.randomUUID(),
                List.of(QaPorts.MessageRef.user(first.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
    }

    @Test
    void currentPathRejectsCrossSessionDeletedAndBrokenBranchLinks() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID s1 = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID s2 = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted a = ask(service, s1, "会话一问题", null, "0", UUID.randomUUID(), null);
        fixture.complete(s1, a.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted b = ask(service, s2, "会话二问题", null, "0", UUID.randomUUID(), null);
        fixture.complete(s2, b.answerVersionId(), "COMPLETED", null);

        assertThatThrownBy(() -> ports.readCurrentPath(s1, List.of(
                QaPorts.MessageRef.user(a.questionVersionId()),
                QaPorts.MessageRef.user(b.questionVersionId()))))
                .isInstanceOf(QaFailure.class);
        assertThatThrownBy(() -> ports.readCurrentPath(s1, List.of(
                QaPorts.MessageRef.user(a.questionVersionId()),
                QaPorts.MessageRef.user(a.questionVersionId()))))
                .isInstanceOf(QaFailure.class);

        service.deleteSession(OWNER, s1);
        assertThatThrownBy(() -> ports.readCurrentPath(s1,
                List.of(QaPorts.MessageRef.user(a.questionVersionId())))).isInstanceOf(QaFailure.class);
    }

    @Test
    void deleteSessionRollsBackWhenRevokeFailsOrPortMissingAndIsIdempotentOnSuccess() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        long seqBefore = streamSeq(sessionId);

        fixture.attachments.revokeFailure = new IllegalStateException("attachment revoke unavailable");
        assertThatThrownBy(() -> service.deleteSession(OWNER, sessionId))
                .isInstanceOf(IllegalStateException.class);
        assertThat(deletedAt(sessionId)).isNull();
        assertThat(streamSeq(sessionId)).isEqualTo(seqBefore);

        fixture.attachments.revokeFailure = null;
        QaSessionService.SessionDeletion deleted = service.deleteSession(OWNER, sessionId);
        assertThat(deleted.confirmation()).isEqualTo("CONFIRMED");
        assertThat(deletedAt(sessionId)).isNotNull();
        assertThat(streamSeq(sessionId)).isEqualTo(seqBefore + 1);
        int revokeCalls = fixture.attachments.revokeCalls.get();
        assertThat(service.deleteSession(OWNER, sessionId).confirmation()).isEqualTo("CONFIRMED");
        assertThat(fixture.attachments.revokeCalls.get()).isEqualTo(revokeCalls);

        UUID missingPortSession = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        var factory = new DefaultListableBeanFactory();
        var withoutAttachments = new QaSessionService(fixture.context.getBean(QaRepository.class), fixture.context.getBean(QaSnapshotAssembler.class), fixture.context.getBeanProvider(QaPorts.SourceAccess.class), fixture.context.getBeanProvider(QaPorts.GenerationIntake.class), fixture.context.getBeanProvider(QaPorts.QaEventPort.class), factory.getBeanProvider(QaPorts.Attachments.class), fixture.context.getBean(QaGenerationService.class));
        var tx = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> withoutAttachments.deleteSession(OWNER,
                missingPortSession))).isInstanceOfSatisfying(QaFailure.class,
                failure -> assertThat(failure.status()).isEqualTo(503));
        assertThat(deletedAt(missingPortSession)).isNull();
    }

    @Test
    void missingObjectForNewSelectionRejectsWithoutArchivingOrWritingGeneration() {
        UUID sessionId = fixture.service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID attachmentId = UUID.randomUUID();
        fixture.attachments.add(sessionId, attachmentId, "draft.pdf", Instant.now().plusSeconds(3600), true);
        fixture.dependencies.newAttachmentStorageMissing = true;

        assertRejectedWithoutWrites(sessionId, 410, "ATTACHMENT_MISSING",
                new GenerationCommand(UUID.randomUUID(), "ASK", "带附件提问", List.of(attachmentId),
                        new GenerationBase(null, "0"), null));

        assertThat(fixture.dependencies.probed.getFirst().newAttachmentIds()).containsExactly(attachmentId);
        var session = fixture.service.getSession(OWNER, sessionId, null);
        assertThat(session.archivedAt()).isNull();
        assertThat(session.historyRevision()).isEqualTo("0");
    }

    @Test
    void newAttachmentExpiringAtLockedValidationDoesNotArchiveSession() {
        UUID sessionId = fixture.service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID attachmentId = UUID.randomUUID();
        fixture.attachments.add(sessionId, attachmentId, "draft.pdf", Instant.now().plusSeconds(3600), true);
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                QaPorts.DependencyResult.NEW_ATTACHMENT_UNAVAILABLE);

        assertRejectedWithoutWrites(sessionId, 410, "ATTACHMENT_EXPIRED",
                new GenerationCommand(UUID.randomUUID(), "ASK", "带附件提问", List.of(attachmentId),
                        new GenerationBase(null, "0"), null));

        assertThat(fixture.service.getSession(OWNER, sessionId, null).archivedAt()).isNull();
    }

    @Test
    void preflightDispositionDecides202EquivalentOverLimit422AndUnavailable503WithoutPartialWrites() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        UUID attachmentId = UUID.randomUUID();
        fixture.attachments.add(sessionId, attachmentId, "draft.pdf", Instant.now().plusSeconds(3600), true);

        fixture.meter.preflightResult = new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.DEFERRED_ATTACHMENT, new QaViews.ContextUsage(1200L, 128000L, 120000L, 118800L, 8000L, "UPPER_BOUND"));
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(UUID.randomUUID(), "ASK", "带附件提问", List.of(attachmentId), new GenerationBase(null, "0"), null));
        assertThat(accepted.questionVersionId()).isNotNull();
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);

        fixture.meter.preflightResult = new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.UNAVAILABLE, QaViews.ContextUsage.unavailable());
        assertRejectedWithoutWrites(sessionId, 503, "QA_CONTEXT_COUNT_UNAVAILABLE",
                new GenerationCommand(UUID.randomUUID(), "ASK", "计量不可用", List.of(attachmentId), new GenerationBase(accepted.answerVersionId(), service.getSession(OWNER, sessionId, null).historyRevision()), null));

        var overLimit = new QaViews.ContextUsage(130000L, 128000L, 120000L, 0L, 8000L, "EXACT");
        fixture.meter.preflightResult = new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.DEFERRED_ATTACHMENT, overLimit);
        assertRejectedWithoutWrites(sessionId, 422, "QA_CONTEXT_LIMIT_EXCEEDED",
                new GenerationCommand(UUID.randomUUID(), "ASK", "已知超限", List.of(attachmentId), new GenerationBase(accepted.answerVersionId(), service.getSession(OWNER, sessionId, null).historyRevision()), null));

        fixture.meter.preflightResult = new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.READY, overLimit);
        assertRejectedWithoutWrites(sessionId, 422, "QA_CONTEXT_LIMIT_EXCEEDED",
                new GenerationCommand(UUID.randomUUID(), "ASK", "已知文本超限", null, new GenerationBase(accepted.answerVersionId(), service.getSession(OWNER, sessionId, null).historyRevision()), null));
    }

    @Test
    void contextPreflightSelectsTheCapFromTheResolvedThinkingLevel() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        var bothLimits = new QaViews.ContextUsage(1400L, 1500L, 900L, 0L, 100L, "EXACT", 1400L);
        fixture.meter.preflightResult = new QaPorts.ContextPreflight(QaPorts.ContextPreflightDisposition.READY,
                bothLimits);
        var base = new GenerationBase(null, "0");
        var off = new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.OFF);

        assertRejectedWithoutWrites(sessionId, 422, "QA_CONTEXT_LIMIT_EXCEEDED",
                new GenerationCommand(UUID.randomUUID(), "ASK", "检查思考档位", null, base, null));
        var accepted = service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(UUID.randomUUID(), "ASK", "检查思考档位", null, base, null, off));
        assertThat(accepted.generationOptions().effective().thinkingLevel()).isEqualTo("OFF");
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);

        var high = new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.HIGH);
        assertRejectedWithoutWrites(sessionId, 422, "QA_CONTEXT_LIMIT_EXCEEDED",
                new GenerationCommand(UUID.randomUUID(), "EDIT", "修改问题", null, null,
                        accepted.questionVersionId(), high));
        service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(UUID.randomUUID(), "EDIT", "修改问题", null, null,
                        accepted.questionVersionId(), off));
    }

    @Test
    void optionsAreResolvedFrozenAndIncludedInReplayHash() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null))
                .sessionId();
        UUID requestId = UUID.randomUUID();
        var options = new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.LOW);
        GenerationCommand command = new GenerationCommand(requestId, "ASK", "带选项提问", null, new GenerationBase(null, "0"), null, options);

        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command);
        assertThat(first.generationOptions()).isNotNull();
        assertThat(first.generationOptions().requested().queryRewriteEnabled()).isTrue();
        assertThat(first.generationOptions().effective().thinkingLevel()).isEqualTo("LOW");
        assertThat(fixture.intake.created.getLast().requestedOptions()).isEqualTo(options);

        QaActivityReader activityReader = fixture.context.getBean(QaActivityReader.class);
        UUID activityEventId = fixture.jdbc.queryForObject(
                "SELECT event_id FROM qa_question_activity WHERE question_version_id = ?", UUID.class,
                first.questionVersionId());
        assertThat(activityReader.readByEventId(activityEventId)).hasValueSatisfying(fact -> {
            assertThat(fact.sessionId()).isEqualTo(sessionId);
            assertThat(fact.questionVersionId()).isEqualTo(first.questionVersionId());
            assertThat(fact.countsAsStudent()).isTrue();
        });
        assertThat(activityReader.readByEventId(UUID.randomUUID())).isEmpty();

        QaViews.GenerationAccepted replay = service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command);
        assertThat(replay.answerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);

        GenerationCommand conflicting = new GenerationCommand(requestId, "ASK", "带选项提问", null, new GenerationBase(null, "0"), null, new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.LOW));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, conflicting))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);
    }

    @Test
    void consistentSnapshotBindsDeleteRevisionAcrossConcurrentMessageDelete() throws Exception {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted ask = ask(service, sessionId, "快照问题", null, "0",
                UUID.randomUUID(), null);
        fixture.content.putContent(ask.answerVersionId(), "思考", "正文\r\n保留");
        fixture.complete(sessionId, ask.answerVersionId(), "COMPLETED", null);
        long revision = fixture.sessionRevision(sessionId);

        fixture.content.contentReadEntered = new CountDownLatch(1);
        fixture.content.contentReadRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<QaPorts.ConsistentSnapshot> snapshotFuture = pool.submit(
                    () -> ports.readConsistentSnapshot(OWNER, sessionId, null));
            assertThat(fixture.content.contentReadEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<QaViews.SessionSnapshot> deleteFuture = pool.submit(
                    () -> service.deleteMessage(OWNER, sessionId, ask.questionVersionId(),
                            String.valueOf(revision)));
            Thread.sleep(300);
            assertThat(deleteFuture.isDone()).isFalse();
            fixture.content.contentReadRelease.countDown();
            QaPorts.ConsistentSnapshot view = snapshotFuture.get(10, TimeUnit.SECONDS);
            assertThat(view.snapshot().messages()).hasSize(2);
            assertThat(view.deleteRevision()).isZero();
            assertThat(view.historyRevision()).isEqualTo(revision);
            assertThat(view.throughSeq())
                    .isEqualTo(Long.parseLong(view.snapshot().throughSeq()));
            QaViews.SessionSnapshot deleted = deleteFuture.get(10, TimeUnit.SECONDS);
            assertThat(deleted.messages()).isEmpty();
            QaPorts.ConsistentSnapshot afterDelete = ports.readConsistentSnapshot(OWNER,
                    sessionId, null);
            assertThat(afterDelete.snapshot().messages()).isEmpty();
            assertThat(afterDelete.deleteRevision()).isEqualTo(revision + 1);
            assertThat(afterDelete.historyRevision()).isEqualTo(revision + 1);
        } finally {
            fixture.content.contentReadRelease.countDown();
            fixture.content.contentReadEntered = null;
            fixture.content.contentReadRelease = null;
            pool.shutdownNow();
        }
    }

    @Test
    void deleteSessionLocksSessionBeforeRevokingAttachments() throws Exception {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        fixture.attachments.revokeEntered = new CountDownLatch(1);
        fixture.attachments.revokeRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<QaSessionService.SessionDeletion> deletion = pool.submit(
                    () -> service.deleteSession(OWNER, sessionId));
            assertThat(fixture.attachments.revokeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> lockSessionRowOnSecondConnection(sessionId))
                    .isInstanceOfSatisfying(java.sql.SQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("55P03"));
            fixture.attachments.revokeRelease.countDown();
            assertThat(deletion.get(10, TimeUnit.SECONDS).confirmation())
                    .isEqualTo("CONFIRMED");
            assertThat(deletedAt(sessionId)).isNotNull();
        } finally {
            fixture.attachments.revokeRelease.countDown();
            fixture.attachments.revokeEntered = null;
            fixture.attachments.revokeRelease = null;
            pool.shutdownNow();
        }
    }

    @Test
    void currentPathRejectsMixedSiblingAnswerBranchesAndAllowsFailedParent() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted first = ask(service, sessionId, "分支问题", null, "0",
                UUID.randomUUID(), null);
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted regenerated = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, null, first.answerVersionId()));
        fixture.complete(sessionId, regenerated.answerVersionId(), "COMPLETED", null);
        QaViews.SessionSnapshot snapshot = service.getSession(OWNER, sessionId, null);
        service.activateAnswer(OWNER, sessionId, first.answerVersionId(),
                snapshot.historyRevision());
        QaViews.GenerationAccepted child = ask(service, sessionId, "子问题",
                first.answerVersionId(),
                service.getSession(OWNER, sessionId, null).historyRevision(), UUID.randomUUID(),
                null);
        assertThatThrownBy(() -> ports.readCurrentPath(sessionId, List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.assistant(regenerated.answerVersionId()),
                QaPorts.MessageRef.user(child.questionVersionId()))))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        assertThatThrownBy(() -> ports.readCurrentPath(sessionId, List.of(
                QaPorts.MessageRef.user(child.questionVersionId()))))
                .isInstanceOf(QaFailure.class);

        UUID failedSession = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted failed = ask(service, failedSession, "失败问题", null, "0",
                UUID.randomUUID(), null);
        fixture.complete(failedSession, failed.answerVersionId(), "FAILED", "MODEL_FAILURE");
        QaViews.GenerationAccepted afterFailure = ask(service, failedSession, "失败后问题",
                failed.answerVersionId(),
                service.getSession(OWNER, failedSession, null).historyRevision(),
                UUID.randomUUID(), null);
        QaPorts.FrozenPath path = ports.readCurrentPath(failedSession, List.of(
                QaPorts.MessageRef.user(failed.questionVersionId()),
                QaPorts.MessageRef.user(afterFailure.questionVersionId())));
        assertThat(path.orderedMessages()).extracting(QaPorts.FrozenMessage::text)
                .containsExactly("失败问题", "失败后问题");
    }

    @Test
    void realPathContextMeterMeasuresFirstQuestionAndHistoryWithoutThinking() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID requestId = UUID.randomUUID();
        String firstText = "首问  \r\n保留";
        GenerationCommand firstCommand = new GenerationCommand(requestId, "ASK", firstText, null, new GenerationBase(null, "0"), null);
        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, firstCommand);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_activity WHERE session_id = ?", Integer.class,
                sessionId)).isEqualTo(1);
        QaViews.GenerationAccepted replay = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, firstCommand);
        assertThat(replay.answerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_activity WHERE session_id = ?", Integer.class,
                sessionId)).isEqualTo(1);
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        String content = "历史正文\r\n逐字[cite:3]";
        fixture.content.putContent(first.answerVersionId(), "很长的思考".repeat(200), content);

        PathContextMeter meter = new PathContextMeter((sid, refs) -> ports.readCurrentPath(sid, refs), PathContextMeter.SYSTEM_PROMPT, new RagPipeline.ModelLimits(128000, 120000, 8000));
        QaPorts.ContextPreflight firstPreflight = meter.preflight(sessionId, List.of(),
                firstText, List.of());
        assertThat(firstPreflight.disposition())
                .isEqualTo(QaPorts.ContextPreflightDisposition.READY);
        assertThat(firstPreflight.usage().countKind()).isNotEqualTo("UNAVAILABLE");
        assertThat(firstPreflight.usage().usedInputTokens()).isPositive();

        List<QaPorts.MessageRef> historyRefs = List.of(
                QaPorts.MessageRef.user(first.questionVersionId()),
                QaPorts.MessageRef.assistant(first.answerVersionId()));
        QaPorts.FrozenPath history = ports.readCurrentPath(sessionId, historyRefs);
        assertThat(history.orderedMessages()).hasSize(2);
        assertThat(history.orderedMessages().get(0).text()).isEqualTo(firstText);
        assertThat(history.orderedMessages().get(1).text()).isEqualTo(content);
        QaPorts.ContextPreflight historyPreflight = meter.preflight(sessionId, historyRefs,
                "追问", List.of());
        assertThat(historyPreflight.disposition())
                .isEqualTo(QaPorts.ContextPreflightDisposition.READY);
        assertThat(historyPreflight.usage().usedInputTokens())
                .isGreaterThan(firstPreflight.usage().usedInputTokens());
        fixture.content.putContent(first.answerVersionId(), null, content);
        QaPorts.ContextPreflight withoutThinking = meter.preflight(sessionId, historyRefs,
                "追问", List.of());
        assertThat(withoutThinking.usage()).isEqualTo(historyPreflight.usage());
    }

    @Test
    void replayUsesFrozenOptionsBeforeCurrentPolicyValidation() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaGenerationOptions.Request options = new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.HIGH);
        UUID requestId = UUID.randomUUID();
        GenerationCommand command = new GenerationCommand(requestId, "ASK", "冻结选项", null, new GenerationBase(null, "0"), null, options);
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, command);
        assertThat(accepted.generationOptions().effective().thinkingLevel()).isEqualTo("HIGH");

        QaGenerationService narrowPolicy = generationService(QaGenerationOptions.Policy.unverifiedModel());
        QaViews.GenerationAccepted replay = narrowPolicy.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, command);
        assertThat(replay.answerVersionId()).isEqualTo(accepted.answerVersionId());
        assertThat(replay.generationOptions().effective().thinkingLevel()).isEqualTo("HIGH");

        GenerationCommand conflicting = new GenerationCommand(requestId, "ASK", "冻结选项", null, new GenerationBase(null, "0"), null, new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.HIGH));
        assertThatThrownBy(() -> narrowPolicy.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, conflicting)).isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);
        assertThatThrownBy(() -> narrowPolicy.acceptGeneration(OWNER, AccessLevel.STUDENT,
                sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", "新请求", null, new GenerationBase(null, "0"), null, options)))
                .isInstanceOf(QaGenerationOptions.UnsupportedOptionException.class);
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);
    }

    @Test
    void replayOfOmittedThinkingLevelKeepsTheFrozenDefaultAndRequestShape() {
        var source = fixture.dataSource;
        fixture.close();
        String version = QaGenerationOptions.versionFor("fixture-model", 1, "profile");
        var frozenPolicy = new QaGenerationOptions.Policy(version, true,
                QaGenerationOptions.Policy.dashScopeVerified().supportedThinkingLevels());
        fixture = QaPersistenceIT.Fixture.open(source,
                new QaTestDoubles.FakeGenerationIntake(frozenPolicy),
                new QaTestDoubles.FakeActivityRoute(2));
        UUID sessionId = fixture.service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID requestId = UUID.randomUUID();
        GenerationBase base = new GenerationBase(null, "0");
        var command = new GenerationCommand(requestId, "ASK", "冻结默认选项", null, base, null, null);
        QaViews.GenerationAccepted accepted = fixture.service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, command);

        QaGenerationService current = generationService(QaGenerationOptions.Policy.dashScopeVerified());
        QaViews.GenerationAccepted replay = current.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                command);
        assertThat(replay.answerVersionId()).isEqualTo(accepted.answerVersionId());
        assertThat(replay.generationOptions()).isEqualTo(accepted.generationOptions());
        assertThat(replay.generationOptions().requested().thinkingLevel()).isNull();
        assertThat(replay.generationOptions().effective().thinkingLevel()).isEqualTo("MEDIUM");
        assertThat(replay.generationOptions().version()).isEqualTo(version);

        var explicit = new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.MEDIUM);
        var changed = new GenerationCommand(requestId, "ASK", "冻结默认选项", null, base, null, explicit);
        assertThatThrownBy(() -> current.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, changed))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);
    }

    private QaGenerationService generationService(QaGenerationOptions.Policy policy) {
        var policies = new StaticListableBeanFactory();
        policies.addBean("policy", policy);
        var context = fixture.context;
        return new QaGenerationService(context.getBean(QaRepository.class),
                context.getBean(QaSnapshotAssembler.class), context.getBeanProvider(QaPorts.Attachments.class),
                context.getBeanProvider(QaPorts.DependencyAccess.class), context.getBeanProvider(QaPorts.GenerationIntake.class),
                context.getBeanProvider(QaPorts.BudgetPrecheck.class), context.getBeanProvider(QaPorts.ContextMeter.class),
                context.getBeanProvider(QaPorts.QaEventPort.class), context.getBeanProvider(QaPorts.ActivityPublisher.class),
                policies.getBeanProvider(QaGenerationOptions.Policy.class), context.getBean(PlatformTransactionManager.class),
                300000L);
    }

    private void lockSessionRowOnSecondConnection(UUID sessionId) throws Exception {
        try (var connection = fixture.dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement(
                    "SELECT id FROM qa_session WHERE id = ? FOR UPDATE NOWAIT")) {
                statement.setObject(1, sessionId);
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    connection.rollback();
                }
            }
        }
    }

    private QaViews.GenerationAccepted ask(QaSessionService service, UUID sessionId, String text,
            UUID tail, String revision, UUID requestId, QaGenerationOptions.Request options) {
        return service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(requestId, "ASK", text, null, new GenerationBase(tail, revision), null, options));
    }

    private void assertRejectedWithoutWrites(UUID sessionId, int status, String code,
            GenerationCommand command) {
        long questions = fixture.count("qa_question_version");
        long answers = fixture.count("qa_answer_version");
        long activities = fixture.count("qa_question_activity");
        int intakeCreated = fixture.intake.created.size();
        long seq = streamSeq(sessionId);
        assertThatThrownBy(() -> fixture.service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(status);
                    assertThat(failure.code()).isEqualTo(code);
                });
        assertThat(fixture.count("qa_question_version")).isEqualTo(questions);
        assertThat(fixture.count("qa_answer_version")).isEqualTo(answers);
        assertThat(fixture.count("qa_question_activity")).isEqualTo(activities);
        assertThat(fixture.intake.created).hasSize(intakeCreated);
        assertThat(streamSeq(sessionId)).isEqualTo(seq);
    }

    private long streamSeq(UUID sessionId) {
        Long value = fixture.jdbc.queryForObject("SELECT stream_seq FROM qa_session WHERE id = ?",
                Long.class, sessionId);
        return value == null ? 0 : value;
    }

    private Object deletedAt(UUID sessionId) {
        return fixture.jdbc.queryForObject("SELECT deleted_at FROM qa_session WHERE id = ?", Object.class,
                sessionId);
    }
}
