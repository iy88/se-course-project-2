package io.github.iy88.project2.qa;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalContext;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Additional PostgreSQL branch coverage for QA guards, origins, roles and feedback states. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaGuardsIT {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000051");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000052");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000061");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000062");

    private JdbcTemplate adminJdbc;
    private String database;
    private QaPersistenceIT.Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_qa_guards_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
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
    void paginatesOwnedHistoryAndValidatesOriginsAndRoles() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot course = service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null));
        assertThat(course.origin().titleSnapshots().courseTitle()).isEqualTo("示例课程");
        QaViews.SessionSnapshot section = service.createSession(OWNER,
                new CreateSessionCommand("SECTION", COURSE, SECTION, null));
        assertThat(section.origin().sectionId()).isEqualTo(SECTION);
        UUID materialVersion = UUID.randomUUID();
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("MATERIAL", null, null, materialVersion))).isInstanceOf(QaFailure.class);
        QaViews.SessionSnapshot material = service.createSession(OWNER,
                new CreateSessionCommand("MATERIAL", COURSE, SECTION, materialVersion));
        assertThat(material.origin().sectionId()).isEqualTo(SECTION);
        assertThat(material.origin().type()).isEqualTo("MATERIAL");
        assertThat(material.origin().materialVersionId()).isEqualTo(materialVersion);
        fixture.sourceAccess.unavailable = true;
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        fixture.sourceAccess.unavailable = false;

        QaViews.SessionSnapshot first = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        QaViews.SessionSnapshot second = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        QaViews.SessionSnapshot third = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        QaViews.GenerationAccepted firstAsk = ask(first.sessionId(), "历史一", null, "0");
        fixture.complete(first.sessionId(), firstAsk.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted secondAsk = ask(second.sessionId(), "历史二", null, "0");
        fixture.complete(second.sessionId(), secondAsk.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted thirdAsk = ask(third.sessionId(), "历史三", null, "0");
        fixture.complete(third.sessionId(), thirdAsk.answerVersionId(), "COMPLETED", null);
        fixture.jdbc.update("UPDATE qa_session SET last_activity_at = now() - interval '3 minutes'"
                + " WHERE id = ?", first.sessionId());
        fixture.jdbc.update("UPDATE qa_session SET last_activity_at = now() - interval '2 minutes'"
                + " WHERE id = ?", second.sessionId());
        fixture.jdbc.update("UPDATE qa_session SET last_activity_at = now() - interval '1 minute'"
                + " WHERE id = ?", third.sessionId());
        QaViews.SessionPage pageOne = service.listSessions(OWNER, 1, 2);
        assertThat(pageOne.total()).isEqualTo(3);
        assertThat(pageOne.items()).extracting(QaViews.SessionListItem::sessionId)
                .containsExactly(third.sessionId(), second.sessionId());
        QaViews.SessionPage pageTwo = service.listSessions(OWNER, 2, 2);
        assertThat(pageTwo.items()).extracting(QaViews.SessionListItem::sessionId)
                .containsExactly(first.sessionId());
        assertThat(service.listSessions(OTHER, 1, 20).total()).isZero();
        assertThatThrownBy(() -> service.listSessions(OWNER, 0, 20))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(400));

        UUID pendingActor = UUID.randomUUID();
        QaViews.SessionSnapshot pendingSession = service.createSession(pendingActor,
                new CreateSessionCommand("DIRECT", null, null, null));
        service.acceptGeneration(pendingActor, AccessLevel.PENDING_TEACHER,
                pendingSession.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "待批教师", null, new GenerationBase(null, "0"), null));
        assertThat(fixture.jdbc.queryForObject(
                "SELECT counts_as_student FROM qa_question_activity WHERE session_id = ?",
                Boolean.class, pendingSession.sessionId())).isFalse();
        UUID adminActor = UUID.randomUUID();
        QaViews.SessionSnapshot adminSession = service.createSession(adminActor,
                new CreateSessionCommand("DIRECT", null, null, null));
        service.acceptGeneration(adminActor, AccessLevel.ADMIN, adminSession.sessionId(),
                new GenerationCommand(UUID.randomUUID(), "ASK", "管理员问答", null, new GenerationBase(null, "0"), null));
        assertThat(fixture.jdbc.queryForObject(
                "SELECT counts_as_student FROM qa_question_activity WHERE session_id = ?",
                Boolean.class, adminSession.sessionId())).isFalse();
        assertThat(service.getSession(pendingActor, pendingSession.sessionId(), null).origin().type())
                .isEqualTo("DIRECT");
    }

    @Test
    void rejectsInvalidTargetsReplaysAndCrossUserAccess() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot s1 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id1 = s1.sessionId();
        QaViews.GenerationAccepted ask1 = ask(id1, "第一问", null, "0");
        assertThatThrownBy(() -> service.deleteSession(OWNER, id1))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("GENERATION_IN_PROGRESS"));
        assertThatThrownBy(() -> service.deleteMessage(OWNER, id1, ask1.questionVersionId(),
                String.valueOf(fixture.sessionRevision(id1))))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("GENERATION_IN_PROGRESS"));
        fixture.complete(id1, ask1.answerVersionId(), "COMPLETED", null);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id1,
                new GenerationCommand(UUID.randomUUID(), "EDIT", "改助手", null, null, ask1.answerVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id1,
                new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, null, ask1.questionVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        QaViews.GenerationAccepted ask2 = ask(id1, "第二问", ask1.answerVersionId(),
                String.valueOf(fixture.sessionRevision(id1)));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id1,
                new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, null, ask2.answerVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("GENERATION_IN_PROGRESS"));
        fixture.complete(id1, ask2.answerVersionId(), "COMPLETED", null);

        QaViews.SessionSnapshot s2 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id2 = s2.sessionId();
        GenerationCommand deletedReplay = new GenerationCommand(UUID.randomUUID(), "ASK", "重放已删会话", null, new GenerationBase(null, "0"), null);
        QaViews.GenerationAccepted accepted2 = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                id2, deletedReplay);
        fixture.complete(id2, accepted2.answerVersionId(), "COMPLETED", null);
        service.deleteSession(OWNER, id2);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id2,
                deletedReplay))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));

        QaViews.SessionSnapshot s3 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id3 = s3.sessionId();
        GenerationCommand deletedTarget = new GenerationCommand(UUID.randomUUID(), "ASK", "删除目标重放", null, new GenerationBase(null, "0"), null);
        QaViews.GenerationAccepted accepted3 = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                id3, deletedTarget);
        fixture.complete(id3, accepted3.answerVersionId(), "COMPLETED", null);
        service.deleteMessage(OWNER, id3, accepted3.questionVersionId(),
                String.valueOf(fixture.sessionRevision(id3)));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id3,
                deletedTarget))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id3,
                new GenerationCommand(UUID.randomUUID(), "ASK", "已删尾提问", null, new GenerationBase(accepted3.answerVersionId(), String.valueOf(fixture.sessionRevision(id3))), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("HISTORY_CHANGED"));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id3,
                new GenerationCommand(UUID.randomUUID(), "EDIT", "改已删", null, null, accepted3.questionVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, id3,
                new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, null, accepted3.answerVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));

        QaViews.SessionSnapshot snapshot1 = service.getSession(OWNER, id1, null);
        assertThatThrownBy(() -> service.getSession(OTHER, id1, null))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.deleteSession(OTHER, id1))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.activateAnswer(OTHER, id1, ask1.answerVersionId(),
                snapshot1.historyRevision()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.deleteMessage(OTHER, id1, ask1.questionVersionId(),
                snapshot1.historyRevision()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> service.acceptGeneration(OTHER, AccessLevel.STUDENT, id1,
                new GenerationCommand(UUID.randomUUID(), "ASK", "他人提问", null, new GenerationBase(ask2.answerVersionId(), snapshot1.historyRevision()), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));

    }

    @Test
    void replacedPublicationArchivesBeforeNextGenerationWithoutErasingTheAnswer() {
        var session = fixture.service.createSession(OWNER, new CreateSessionCommand("COURSE", COURSE, null, null));
        UUID id = session.sessionId();
        var first = ask(id, "课程正文", null, "0");
        UUID answer = first.answerVersionId();
        var ref = new SectionRef(COURSE, UUID.randomUUID(), SECTION, "SECTION_BODY", 1L,
                "generation", "scope", "chunk");
        fixture.jdbc.update("UPDATE qa_answer_version SET course_evidence = CAST(? AS jsonb) WHERE id = ?",
                new io.github.iy88.project2.qa.stream.StreamPayloadCodec().write(List.of(ref)), answer);
        fixture.content.putContent(answer, null, "保留原回答");
        fixture.complete(id, answer, "COMPLETED", null);
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                "COURSE_CONTENT_UNAVAILABLE");
        assertThatThrownBy(() -> ask(id, "追问", answer, String.valueOf(fixture.sessionRevision(id))))
                .isInstanceOf(QaArchivedFailure.class);
        var archived = fixture.service.getSession(OWNER, id, null);
        assertThat(archived.archiveReason()).isEqualTo("COURSE_CONTENT_UNAVAILABLE");
        var message = (QaViews.AssistantMessageView) archived.messages().getLast();
        assertThat(message.content()).isEqualTo("保留原回答");
        assertThat(message.hasCourseEvidence()).isTrue();
        assertThat(archived.sourceSummaries()).isEmpty();
        assertThat(fixture.intake.created).hasSize(1);
    }

    @Test
    void archivesSessionAndBlocksFrozenPorts() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        QaViews.SessionSnapshot s4 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id4 = s4.sessionId();
        QaViews.GenerationAccepted ask4 = ask(id4, "将归档", null, "0");
        fixture.complete(id4, ask4.answerVersionId(), "COMPLETED", null);
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "ATTACHMENT_EXPIRED");
        assertThatThrownBy(() -> ask(id4, "触发归档", ask4.answerVersionId(),
                String.valueOf(fixture.sessionRevision(id4))))
                .isInstanceOf(QaArchivedFailure.class);
        fixture.dependencies.result = QaPorts.DependencyResult.valid();
        QaViews.SessionSnapshot archived4 = service.getSession(OWNER, id4, null);
        assertThat(archived4.archiveReason()).isEqualTo("ATTACHMENT_EXPIRED");
        assertThatThrownBy(() -> service.activateAnswer(OWNER, id4, ask4.answerVersionId(),
                archived4.historyRevision()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        assertThatThrownBy(() -> service.deleteMessage(OWNER, id4, ask4.questionVersionId(),
                archived4.historyRevision()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        assertThatThrownBy(() -> ask(id4, "归档后", ask4.answerVersionId(),
                archived4.historyRevision()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        assertThatThrownBy(() -> ports.readFrozenPath(
                fixture.persistGenerationForAnswer(ask4.answerVersionId()), id4,
                List.of(QaPorts.MessageRef.user(ask4.questionVersionId()))))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        var tx4 = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        assertThatThrownBy(() -> tx4.executeWithoutResult(status -> ports.lockForGeneration(id4,
                UUID.randomUUID(), ask4.answerVersionId())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        assertThatThrownBy(() -> ports.readOwnedSnapshot(OTHER, id4, null))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));

    }

    @Test
    void enforcesBudgetContextAndPortCompletionGuards() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        QaViews.SessionSnapshot s5 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id5 = s5.sessionId();
        fixture.budget.result = new QaPorts.BudgetResult(QaPorts.BudgetState.EXHAUSTED, 7L);
        assertThatThrownBy(() -> ask(id5, "预算耗尽", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(429);
                    assertThat(failure.code()).isEqualTo("MODEL_BUDGET_EXCEEDED");
                    assertThat(failure.retryAfterSeconds()).isEqualTo(7L);
                });
        fixture.budget.result = new QaPorts.BudgetResult(QaPorts.BudgetState.CONCURRENCY_LIMITED, null);
        assertThatThrownBy(() -> ask(id5, "并发限制", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo("MODEL_BUDGET_CONCURRENCY_LIMITED"));
        fixture.budget.result = new QaPorts.BudgetResult(QaPorts.BudgetState.UNAVAILABLE, null);
        assertThatThrownBy(() -> ask(id5, "预算不可用", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        fixture.budget.result = new QaPorts.BudgetResult(QaPorts.BudgetState.ALLOW, null);
        fixture.meter.result = new QaViews.ContextUsage(null, null, null, null, null, "UNAVAILABLE");
        assertThatThrownBy(() -> ask(id5, "上下文未知", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo("QA_CONTEXT_COUNT_UNAVAILABLE"));
        fixture.meter.result = new QaViews.ContextUsage(130000L, 128000L, 120000L, 0L, 8000L, "EXACT");
        assertThatThrownBy(() -> ask(id5, "上下文超限", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo("QA_CONTEXT_LIMIT_EXCEEDED"));
        fixture.meter.result = new QaViews.ContextUsage(1000L, 128000L, 120000L, 119000L, 8000L, "EXACT");
        assertThat(fixture.intake.createdFor(id5)).isEmpty();
        QaViews.GenerationAccepted ask5 = ask(id5, "正常问题", null, "0");
        UUID answer5 = ask5.answerVersionId();
        var tx5 = new TransactionTemplate(fixture.context.getBean(PlatformTransactionManager.class));
        tx5.executeWithoutResult(status -> {
            assertThat(ports.lockStagePath(id5, OWNER, ask5.questionVersionId(), answer5)).isTrue();
            assertThat(ports.lockStagePath(id5, OTHER, ask5.questionVersionId(), answer5)).isFalse();
            assertThat(ports.lockStagePath(id5, OWNER, UUID.randomUUID(), answer5)).isFalse();
            assertThat(ports.lockStagePath(id5, OWNER, ask5.questionVersionId(), UUID.randomUUID())).isFalse();
        });
        tx5.executeWithoutResult(status -> ports.validateOwnerAndPath(id5, UUID.randomUUID(),
                answer5));
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.validateOwnerAndPath(
                id5, null, answer5))).isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.lockForGeneration(
                id5, UUID.randomUUID(), UUID.randomUUID()))).isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.completeInTx(
                null, answer5, "COMPLETED", null, Instant.now())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.completeInTx(
                UUID.randomUUID(), answer5, "RUNNING", null, Instant.now())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.completeInTx(
                UUID.randomUUID(), answer5, "FAILED", null, Instant.now())))
                .isInstanceOf(IllegalArgumentException.class);
        UUID generation5 = fixture.persistGenerationForAnswer(answer5);
        tx5.executeWithoutResult(status -> ports.completeInTx(generation5, answer5,
                "COMPLETED", null, Instant.now()));
        tx5.executeWithoutResult(status -> ports.completeInTx(UUID.randomUUID(), answer5,
                "FAILED", "LATE_FAILURE", Instant.now()));
        assertThat(fixture.jdbc.queryForObject(
                "SELECT state FROM qa_answer_version WHERE id = ?", String.class, answer5))
                .isEqualTo("COMPLETED");
        assertThatThrownBy(() -> tx5.executeWithoutResult(status -> ports.completeInTx(
                UUID.randomUUID(), UUID.randomUUID(), "COMPLETED", null, Instant.now())))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
        fixture.intake.finish(id5);

    }

    @Test
    void everyOperationKeepsTheFrozenScopeForOriginalAndRewrittenQueries() {
        UUID version = UUID.randomUUID();
        for (var command : List.of(new CreateSessionCommand("DIRECT", null, null, null),
                new CreateSessionCommand("COURSE", COURSE, null, null),
                new CreateSessionCommand("SECTION", COURSE, SECTION, null),
                new CreateSessionCommand("MATERIAL", COURSE, SECTION, version),
                new CreateSessionCommand("MATERIAL", COURSE, null, version))) {
            for (boolean rewrite : List.of(true, false)) {
                UUID id = fixture.service.createSession(OWNER, command).sessionId();
                var options = new QaGenerationOptions.Request(rewrite, null);
                var scope = new EvidenceSearchPort.Scope(command.courseId(), command.sectionId(),
                        command.sectionId() == null ? null : command.materialVersionId());
                var first = assertQueries(id, new GenerationCommand(UUID.randomUUID(), "ASK", "initial", null,
                        new GenerationBase(null, "0"), null, options), scope, false);
                var follow = assertQueries(id, new GenerationCommand(UUID.randomUUID(), "ASK", "follow", null,
                        new GenerationBase(first.answerVersionId(), String.valueOf(fixture.sessionRevision(id))),
                        null, options), scope, false);
                var edit = assertQueries(id, new GenerationCommand(UUID.randomUUID(), "EDIT", "edited", null,
                        null, follow.questionVersionId(), options), scope, false);
                var failed = assertQueries(id, new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null,
                        null, edit.answerVersionId(), options), scope, true);
                assertQueries(id, new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null,
                        null, failed.answerVersionId(), options), scope, false);
            }
        }
    }

    private QaViews.GenerationAccepted assertQueries(UUID session, GenerationCommand command,
            EvidenceSearchPort.Scope expected, boolean fail) {
        var accepted = fixture.service.acceptGeneration(OWNER, AccessLevel.STUDENT, session, command);
        fixture.complete(session, accepted.answerVersionId(), fail ? "FAILED" : "COMPLETED", fail ? "MODEL_FAILURE" : null);
        var task = fixture.intake.created.getLast();
        var path = fixture.ports.readFrozenPath(task.generationId(), session, task.orderedContext());
        String original = RagPipeline.currentQuestion(path);
        var queries = new java.util.ArrayList<String>();
        var rag = new RagPipeline(query -> {
            assertThat(query.scope()).isEqualTo(expected);
            queries.add(query.text());
            return new EvidenceSearchPort.ChannelResults(List.of());
        }, org.mockito.Mockito.mock(QaMediaPort.class), new Utf8UpperBoundTokenCounter(100L));
        var plan = new RetrievalPlan("test", List.of(new RetrievalPlan.QueryPlan("rewritten")), false, null);
        rag.retrieveCandidates(path, new RagPipeline.Request(session, "system",
                new RagPipeline.ModelLimits(10000, 8000, 1000)),
                List.of(new RagPipeline.QueryVector(original, new float[] {1f}),
                        new RagPipeline.QueryVector("rewritten", new float[] {1f})),
                new RetrievalContext(RetrievalOptions.defaults(), plan, List.of(), null));
        assertThat(queries).isEqualTo(command.options().queryRewriteEnabled()
                ? List.of(original, "rewritten") : List.of(original));
        return accepted;
    }

    @Test
    void freezesOnlyLiveCompletedContextMessages() {
        QaSessionService service = fixture.service;
        QaSessionPorts ports = fixture.ports;
        QaViews.SessionSnapshot s6 = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID id6 = s6.sessionId();
        QaViews.GenerationAccepted ask6 = ask(id6, "失败冻结", null, "0");
        fixture.complete(id6, ask6.answerVersionId(), "FAILED", "MODEL_FAILURE");
        UUID generation6 = fixture.persistGenerationForAnswer(ask6.answerVersionId());
        QaPorts.FrozenPath frozen = ports.readFrozenPath(generation6, id6,
                List.of(QaPorts.MessageRef.user(ask6.questionVersionId())));
        assertThat(frozen.orderedMessages()).hasSize(1);
        assertThat(frozen.orderedMessages().getFirst().role()).isEqualTo("USER");
        assertThatThrownBy(() -> ports.readFrozenPath(generation6, id6,
                List.of(QaPorts.MessageRef.user(UUID.randomUUID()))))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("STALE"));
    }

    @Test
    void bindsCitationEvidenceAndRestrictsFeedbackByState() {
        QaSessionService service = fixture.service;
        QaFeedbackService feedback = fixture.feedback;
        QaViews.SessionSnapshot session = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null));
        UUID sessionId = session.sessionId();
        QaViews.GenerationAccepted first = ask(sessionId, "引用反馈问题", null, "0");
        UUID citationId = UUID.randomUUID();
        UUID secondCitationId = UUID.randomUUID();
        fixture.content.put(first.answerVersionId(), null, "回答正文",
                List.of(citation(first.answerVersionId(), citationId, 1),
                        citation(first.answerVersionId(), secondCitationId, 2)));
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        UUID feedbackId = UUID.randomUUID();
        fixture.authorizer.allow(feedbackId, OWNER);
        QaPorts.EvidenceBinding binding = fixture.bind(feedbackId, OWNER, "citation", citationId);
        assertThat(binding.citationIds()).containsExactly(citationId);
        assertThat(binding.relatedMaterialIds()).hasSize(1);
        assertThatThrownBy(() -> fixture.bind(feedbackId, OWNER, "citation", secondCitationId))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FEEDBACK_EVIDENCE_CONFLICT"));
        assertThat(feedback.readFeedbackEvidence(feedbackId, OWNER).content())
                .isEqualTo("回答正文");
        assertThat(feedback.readFeedbackEvidence(feedbackId, OTHER).contentAuthorized()).isFalse();
        QaViews.GenerationAccepted second = ask(sessionId, "第五问", first.answerVersionId(),
                String.valueOf(fixture.sessionRevision(sessionId)));
        fixture.complete(sessionId, second.answerVersionId(), "COMPLETED", null);
        assertThatThrownBy(() -> fixture.bind(feedbackId, OWNER, "answer", second.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("FEEDBACK_EVIDENCE_CONFLICT"));
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OTHER, "answer",
                first.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OWNER, "citation",
                UUID.randomUUID()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OWNER, "material",
                first.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        QaViews.GenerationAccepted third = ask(sessionId, "第三问", second.answerVersionId(),
                String.valueOf(fixture.sessionRevision(sessionId)));
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OWNER, "answer",
                third.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("QA_TARGET_NOT_FEEDBACKABLE"));
        fixture.complete(sessionId, third.answerVersionId(), "COMPLETED", null);
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "SOURCE_EXPIRED");
        assertThatThrownBy(() -> ask(sessionId, "归档反馈", third.answerVersionId(),
                String.valueOf(fixture.sessionRevision(sessionId))))
                .isInstanceOf(QaArchivedFailure.class);
        fixture.dependencies.result = QaPorts.DependencyResult.valid();
        UUID rejected = UUID.randomUUID();
        assertThatThrownBy(() -> fixture.bind(rejected, OWNER, "answer", first.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        assertThat(feedback.readFeedbackEvidence(feedbackId, OWNER).questionText())
                .isEqualTo("引用反馈问题");
        service.deleteSession(OWNER, sessionId);
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OWNER, "answer",
                first.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_DELETED"));
        assertThat(feedback.readFeedbackEvidence(feedbackId, OWNER).content())
                .isEqualTo("回答正文");
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_feedback_evidence WHERE feedback_id = ?", Integer.class,
                rejected)).isZero();
    }

    @Test
    void rejectsForgedOriginSnapshotsAndKeepsVerifiedAttribution() {
        QaSessionService service = fixture.service;
        long before = fixture.count("qa_session");
        UUID actualCourse = UUID.randomUUID();
        fixture.sourceAccess.override = new QaPorts.OriginSnapshot(QaPorts.OriginType.COURSE, null, null, null, new QaViews.TitleSnapshots("伪课程", null, null));
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        fixture.sourceAccess.override = new QaPorts.OriginSnapshot(QaPorts.OriginType.COURSE, actualCourse, null, null, new QaViews.TitleSnapshots("另一课程", null, null));
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        fixture.sourceAccess.override = new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, COURSE, null, null, new QaViews.TitleSnapshots("课程", null, null));
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("SECTION", COURSE, SECTION, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        assertThat(fixture.count("qa_session")).isEqualTo(before);

        fixture.sourceAccess.override = null;
        QaViews.SessionSnapshot verified = service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null));
        assertThat(verified.origin().courseId()).isEqualTo(COURSE);
        assertThat(verified.origin().titleSnapshots().courseTitle()).isEqualTo("示例课程");
    }

    @Test
    void snapshotReadsExactOriginalChannelsAndAllSentSources() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted ask = ask(sessionId, "原问题", null, "0");
        String thinking = "思考\r\n带空格 ";
        String content = "  正文第一行\r\n[cite:3]\n\n尾部 😀 ";
        fixture.content.putContent(ask.answerVersionId(), thinking, content);
        QaPorts.CitationRecord sent = new QaPorts.CitationRecord(UUID.fromString("00000000-0000-4000-8000-0000000000d2"), ask.answerVersionId(), UUID.fromString("00000000-0000-4000-8000-0000000000c1"), UUID.fromString("00000000-0000-4000-8000-0000000000c2"), UUID.fromString("00000000-0000-4000-8000-0000000000c3"), "数据结构", "ds.pdf", "示例课程", List.of(new QaPorts.Locator("PAGE/p=3", null, null)), "AVAILABLE", 3);
        fixture.content.putSentSources(ask.answerVersionId(), List.of(sent));
        fixture.complete(sessionId, ask.answerVersionId(), "COMPLETED", null);

        QaViews.SessionSnapshot snapshot = service.getSession(OWNER, sessionId, null);
        QaViews.AssistantMessageView assistant = snapshot.messages().stream()
                .filter(QaViews.AssistantMessageView.class::isInstance)
                .map(QaViews.AssistantMessageView.class::cast).findFirst().orElseThrow();
        assertThat(assistant.thinking()).isEqualTo(thinking);
        assertThat(assistant.content()).isEqualTo(content);
        assertThat(snapshot.sourceSummaries()).hasSize(1);
        assertThat(snapshot.sourceSummaries().getFirst().citationId())
                .isEqualTo(sent.citationId());
        assertThat(snapshot.sourceSummaries().getFirst().ordinal()).isEqualTo(3);
    }

    @Test
    void deleteMessageReturnsRecoveryReceiptAndKeepsSiblingBranch() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        QaViews.GenerationAccepted first = ask(sessionId, "原始问题", null, "0");
        fixture.complete(sessionId, first.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted edited = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, new GenerationCommand(UUID.randomUUID(), "EDIT", "编辑后的问题", null, null, first.questionVersionId()));
        fixture.complete(sessionId, edited.answerVersionId(), "COMPLETED", null);
        long revision = fixture.sessionRevision(sessionId);

        QaViews.SessionSnapshot deleted = service.deleteMessage(OWNER, sessionId,
                first.questionVersionId(), String.valueOf(revision));
        assertThat(deleted.messages()).hasSize(2);
        assertThat(deleted.tailAnswerVersionId()).isEqualTo(edited.answerVersionId());
        assertThat(deleted.recoveryOperationId()).isNotNull();
        assertThat(deleted.recoveryConfirmation()).isEqualTo("CONFIRMED");
        assertThat(deleted.historyRevision()).isEqualTo(String.valueOf(revision + 1));

        QaViews.SessionSnapshot repeated = service.deleteMessage(OWNER, sessionId,
                first.questionVersionId(), String.valueOf(revision));
        assertThat(repeated.historyRevision()).isEqualTo(deleted.historyRevision());
        assertThat(repeated.recoveryOperationId()).isEqualTo(deleted.recoveryOperationId());
        assertThat(repeated.recoveryConfirmation()).isEqualTo("CONFIRMED");
        assertThat(repeated.messages()).hasSize(2);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM qa_question_version WHERE id = ?", Boolean.class,
                edited.questionVersionId())).isFalse();
    }

    @Test
    void preservesOriginalQuestionAndSeparatesDedupeHashFromNormalization() {
        QaSessionService service = fixture.service;
        UUID sessionId = service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", null, null, null)).sessionId();
        UUID requestId = UUID.randomUUID();
        String original = "  原问题\r\n第二行  ";
        GenerationCommand command = new GenerationCommand(requestId, "ASK", original, null, new GenerationBase(null, "0"), null);
        QaViews.GenerationAccepted accepted = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, command);
        QaViews.SessionSnapshot snapshot = service.getSession(OWNER, sessionId, null);
        var user = (QaViews.UserMessageView) snapshot.messages().getFirst();
        assertThat(user.text()).isEqualTo(original);
        UUID generationId = fixture.persistGenerationForAnswer(accepted.answerVersionId());
        assertThat(fixture.ports.readFrozenPath(generationId, sessionId,
                List.of(QaPorts.MessageRef.user(accepted.questionVersionId())))
                .orderedMessages().getFirst().text()).isEqualTo(original);
        assertThat(service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId, command)
                .answerVersionId()).isEqualTo(accepted.answerVersionId());
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_activity WHERE session_id = ?", Integer.class,
                sessionId)).isEqualTo(1);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(requestId, "ASK", original.trim(), null, new GenerationBase(null, "0"), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
        fixture.complete(sessionId, accepted.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted second = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, sessionId, new GenerationCommand(UUID.randomUUID(), "ASK", original, null, new GenerationBase(accepted.answerVersionId(), service.getSession(OWNER, sessionId, null).historyRevision()), null));
        assertThat(second.sync()).isEqualTo("CURRENT");
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_activity WHERE session_id = ?", Integer.class,
                sessionId)).isEqualTo(2);
        QaViews.UserMessageView secondUser = service.getSession(OWNER, sessionId, null).messages()
                .stream().filter(QaViews.UserMessageView.class::isInstance)
                .map(QaViews.UserMessageView.class::cast).reduce((a, b) -> b).orElseThrow();
        assertThat(secondUser.text()).isEqualTo(original);
    }

    private QaViews.GenerationAccepted ask(UUID sessionId, String text, UUID tail, String revision) {
        return fixture.service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(UUID.randomUUID(), "ASK", text, null, new GenerationBase(tail, revision), null));
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId, UUID citationId, int ordinal) {
        return new QaPorts.CitationRecord(citationId, answerVersionId, UUID.fromString("00000000-0000-4000-8000-0000000000c1"), UUID.fromString("00000000-0000-4000-8000-0000000000c2"), UUID.fromString("00000000-0000-4000-8000-0000000000c3"), "数据结构", "ds.pdf", "示例课程", List.of(new QaPorts.Locator("PAGE/p=3", null, null)), "AVAILABLE", ordinal);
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
