package io.github.iy88.project2.qa;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** PostgreSQL acceptance flows for QA-01/02/04/05/06/07/13 and feedback evidence retention. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaFlowIT {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000071");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000072");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000073");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000074");

    private JdbcTemplate adminJdbc;
    private String database;
    private QaPersistenceIT.Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_qa_flow_" + UUID.randomUUID().toString().replace("-", "");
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

    @ParameterizedTest
    @ValueSource(strings = {"40P01", "40001"})
    void retriesRolledBackAcceptanceInFreshTransaction(String sqlState) {
        var session = createDirect(fixture.service);
        failQuestionInsert(sqlState, 1);
        var accepted = ask(session.sessionId(), "冲突后重试", null, "0");
        assertThat(insertAttempts()).isEqualTo(2);
        assertThat(fixture.jdbc.queryForObject("select count(*) from qa_question_version", Integer.class))
                .isEqualTo(1);
        assertThat(fixture.intake.createdFor(session.sessionId())).hasSize(1);
        assertThat(fixture.service.getSession(OWNER, session.sessionId(), null).tailAnswerVersionId())
                .isEqualTo(accepted.answerVersionId());
    }

    @Test
    void returnsStableFailureWhenSecondAttemptAlsoRollsBack() {
        var session = createDirect(fixture.service);
        failQuestionInsert("40001", 3);
        assertThatThrownBy(() -> ask(session.sessionId(), "持续冲突", null, "0"))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("TRANSACTION_RETRY_EXHAUSTED");
                });
        assertThat(insertAttempts()).isEqualTo(2);
        assertThat(fixture.service.getSession(OWNER, session.sessionId(), null).messages()).isEmpty();
        assertThat(fixture.intake.createdFor(session.sessionId())).isEmpty();
    }

    @Test
    void lockTimeoutDoesNotRetry() {
        var session = createDirect(fixture.service);
        failQuestionInsert("55P03", 1);
        assertThatThrownBy(() -> ask(session.sessionId(), "锁超时", null, "0"))
                .isInstanceOf(RuntimeException.class);
        assertThat(insertAttempts()).isEqualTo(1);
        assertThat(fixture.service.getSession(OWNER, session.sessionId(), null).messages()).isEmpty();
    }

    private void failQuestionInsert(String sqlState, int failures) {
        // Sequence increments survive rollback, so a second insert proves a fresh transaction ran.
        fixture.jdbc.execute("create sequence insert_attempt");
        fixture.jdbc.execute("""
                create function fail_insert() returns trigger language plpgsql as $$
                begin
                    if nextval('insert_attempt') <= %d then
                        raise exception 'injected conflict' using errcode = '%s';
                    end if;
                    return new;
                end; $$
                """.formatted(failures, sqlState));
        fixture.jdbc.execute("""
                create trigger question_conflict before insert on qa_question_version
                for each row execute function fail_insert()
                """);
    }

    private long insertAttempts() {
        return fixture.jdbc.queryForObject("select last_value from insert_attempt", Long.class);
    }

    @Test
    void modelTitleOnlyAppliesToTheFirstCompletedTurnAndPreservesHistory() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释低通滤波", null, "0");
        var titles = fixture.context.getBean(QaSessionTitles.class);
        var request = new QaSessionTitles.Request(session.sessionId(), UUID.randomUUID(), first.answerVersionId());
        assertThat(titles.load(request)).isEmpty();
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), "不应发送", "低通滤波保留低频。", List.of());
        var input = titles.load(request).orElseThrow();
        assertThat(input.answer()).isEqualTo("低通滤波保留低频。");
        assertThat(titles.current(input)).isTrue();
        titles.save(input, "第一行\n第二行");
        assertThat(fixture.service.listSessions(OWNER, 1, 20).items().getFirst().title()).isEqualTo("解释低通滤波");
        titles.save(input, "标题：低通滤波原理");
        titles.save(input, "重复结果");
        assertThat(titles.current(input)).isFalse();
        assertThat(titles.load(request)).isEmpty();
        assertThat(fixture.service.listSessions(OWNER, 1, 20).items().getFirst().title()).isEqualTo("低通滤波原理");
        var snapshot = fixture.service.getSession(OWNER, session.sessionId(), null);
        assertThat(snapshot.generatedTitle()).isEqualTo("低通滤波原理");
        assertThat(snapshot.historyRevision()).isEqualTo("2");
    }

    @Test
    void rollingBackCompletedAnswerAlsoRollsBackTitleAndItsOutboxIntent() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        var generation = fixture.persistGenerationForAnswer(first.answerVersionId());
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                fixture.context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            fixture.ports.completeInTx(generation, first.answerVersionId(), "COMPLETED", null, Instant.now());
            status.setRollbackOnly();
        });
        assertThat(fixture.count("qa_title_task")).isZero();
        assertThat(fixture.jdbc.queryForObject("SELECT count(*) FROM async_outbox WHERE source_type = 'qa_title'",
                Integer.class)).isZero();
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        assertThat(fixture.count("qa_title_task")).isOne();
    }

    @Test
    void changingFirstQuestionBeforeSendFencesTheOldClaim() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "定期记录信号。", List.of());
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var id = fixture.jdbc.queryForObject("SELECT id FROM qa_title_task", UUID.class);
        var claim = tasks.claim(id, 1, epoch()).orElseThrow();
        fixture.service.deleteMessage(OWNER, session.sessionId(), first.questionVersionId(), "2");
        assertThatThrownBy(() -> tasks.beforeSend(claim)).isInstanceOf(IllegalStateException.class);
        tasks.fail(claim, true);
        assertThat(fixture.jdbc.queryForObject("SELECT task_state FROM qa_title_task", String.class))
                .isEqualTo("SKIPPED");
    }

    @Test
    void redeliversAbandonedTitleOnceAndReplaysOnlyCommittedOutputAfterSend() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "采样是定期记录信号。", List.of());
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var id = fixture.jdbc.queryForObject("SELECT id FROM qa_title_task", UUID.class);
        assertThat(fixture.jdbc.queryForObject("""
                SELECT event_or_task_id FROM async_outbox WHERE source_type = 'qa_title'
                """, UUID.class)).isEqualTo(id);
        var abandoned = tasks.claim(id, 1, epoch()).orElseThrow();
        assertThat(tasks.claim(id, 1, epoch())).isEmpty();
        var due = expireTitle(tasks);
        assertThat(tasks.recover(due, null, epoch())).isTrue();
        assertThat(tasks.recover(due, null, epoch())).isFalse();
        assertThatThrownBy(() -> tasks.beforeSend(abandoned)).isInstanceOf(IllegalStateException.class);
        assertThat(tasks.claim(id, 1, epoch())).isEmpty();
        var current = tasks.claim(id, 2, epoch()).orElseThrow();
        tasks.beforeSend(current);
        assertThat(tasks.recover(expireTitle(tasks), "信号采样原理", epoch())).isTrue();
        tasks.finish(current, "迟到结果");
        assertThat(tasks.claim(id, 2, epoch())).isEmpty();
        assertThat(fixture.jdbc.queryForObject("SELECT task_state FROM qa_title_task", String.class))
                .isEqualTo("SUCCEEDED");
        assertThat(fixture.jdbc.queryForObject("SELECT generated_title FROM qa_session", String.class))
                .isEqualTo("信号采样原理");
        assertThat(fixture.jdbc.queryForObject("SELECT count(*) FROM async_outbox WHERE source_type = 'qa_title'",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void missingReceiptCannotTriggerAnotherBillableSend() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "定期记录信号。", List.of());
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var id = fixture.jdbc.queryForObject("SELECT id FROM qa_title_task", UUID.class);
        var claim = tasks.claim(id, 1, epoch()).orElseThrow();
        tasks.beforeSend(claim);
        assertThat(tasks.recover(expireTitle(tasks), null, epoch())).isTrue();
        assertThat(tasks.claim(id, 1, epoch())).isEmpty();
        assertThat(fixture.jdbc.queryForObject("SELECT failure_code FROM qa_title_task", String.class))
                .isEqualTo("TITLE_RESULT_UNKNOWN");
        assertThat(fixture.jdbc.queryForObject("SELECT generated_title FROM qa_session", String.class)).isNull();
    }

    @Test
    void deletionAfterDispatchPreventsTitlePublication() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "定期记录信号。", List.of());
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var id = fixture.jdbc.queryForObject("SELECT id FROM qa_title_task", UUID.class);
        var claim = tasks.claim(id, 1, epoch()).orElseThrow();
        tasks.beforeSend(claim);
        fixture.service.deleteSession(OWNER, session.sessionId());
        tasks.finish(claim, "信号采样原理");
        assertThat(fixture.jdbc.queryForObject("SELECT task_state FROM qa_title_task", String.class))
                .isEqualTo("SKIPPED");
        assertThat(fixture.jdbc.queryForObject("SELECT generated_title FROM qa_session", String.class)).isNull();
    }

    @Test
    void fencedOrReplacedOwnerCannotSendRetryOrTakeOverRecovery() {
        var id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var old = epoch();
        setGate("FENCED", old);
        assertThat(tasks.claim(id, 1, old)).isEmpty();
        setGate("OPEN", old);
        var claim = tasks.claim(id, 1, old).orElseThrow();
        setGate("FENCED", old);
        assertThatThrownBy(() -> tasks.beforeSend(claim)).isInstanceOf(IllegalStateException.class);
        tasks.fail(claim, true);
        var next = UUID.randomUUID();
        setGate("OPEN", next);
        assertThatThrownBy(() -> tasks.beforeSend(claim)).isInstanceOf(IllegalStateException.class);
        tasks.fail(claim, false);
        var due = expireTitle(tasks);
        assertThat(tasks.recover(due, null, old)).isFalse();
        assertThat(tasks.recover(due, null, next)).isTrue();
        assertThat(tasks.claim(id, 2, old)).isEmpty();
        var current = tasks.claim(id, 2, next).orElseThrow();
        tasks.beforeSend(current);
        tasks.finish(current, "采样原理");
        assertThat(fixture.jdbc.queryForObject("SELECT generated_title FROM qa_session", String.class))
                .isEqualTo("采样原理");
    }

    @Test
    void sentCallFromPreviousEpochCannotPublishOrSendAgainEvenWithReceipt() {
        var id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var old = epoch();
        var claim = tasks.claim(id, 1, old).orElseThrow();
        tasks.beforeSend(claim);
        setGate("FENCED", old);
        tasks.finish(claim, "关闸后的标题");
        var due = expireTitle(tasks);
        assertThat(tasks.recover(due, "关闸后的标题", old)).isFalse();
        var next = UUID.randomUUID();
        setGate("OPEN", next);
        tasks.finish(claim, "旧代次标题");
        tasks.fail(claim, true);
        assertThat(tasks.recover(due, "旧代次标题", old)).isFalse();
        assertThat(tasks.recover(due, "旧代次标题", next)).isTrue();
        assertFailedTitle("TITLE_RESULT_UNKNOWN", 1);
    }

    @Test
    void unpublishedIntentWaitsWithoutRedispatchAndExpiresFromAnswerCompletion() {
        var id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        for (int pass = 0; pass < 4; pass++) {
            assertThat(tasks.recover(expireTitle(tasks), null, epoch())).isTrue();
        }
        assertThat(fixture.jdbc.queryForObject("SELECT dispatch_no FROM qa_title_task", Integer.class)).isOne();
        fixture.jdbc.update("""
                UPDATE qa_generation SET accepted_at = now() - interval '20 minutes',
                    ended_at = now() - interval '11 minutes'
                """);
        assertThat(tasks.recover(expireTitle(tasks), null, epoch())).isTrue();
        assertThat(tasks.claim(id, 1, epoch())).isEmpty();
        assertFailedTitle("TITLE_DEADLINE_EXCEEDED", 1);
    }

    @Test
    void aTitleRetryWaitsForProviderCapacityAndKeepsItsOwnRoute() {
        UUID id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        var first = tasks.claim(id, 1, epoch()).orElseThrow();
        Instant available = Instant.now().plusSeconds(45).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        tasks.fail(first, true, available);
        assertThat(fixture.jdbc.queryForObject("""
                SELECT next_publish_at FROM async_outbox
                WHERE source_type='qa_title' AND routing_key='qa.title.0' AND dispatch_no=2
                """, java.sql.Timestamp.class).toInstant()).isEqualTo(available);
        assertThat(tasks.claim(id, 1, epoch())).isEmpty();
        assertThat(tasks.claim(id, 2, epoch()).orElseThrow().callId()).isNotEqualTo(first.callId());
    }

    @Test
    void confirmedDispatchGetsDeliveryGraceButPersistentLossExhaustsThreeAttempts() {
        var id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        fixture.jdbc.update("""
                UPDATE async_outbox SET publish_state = 'CONFIRMED', confirmed_at = now()
                WHERE source_type = 'qa_title'
                """);
        assertThat(tasks.recover(expireTitle(tasks), null, epoch())).isTrue();
        assertThat(fixture.jdbc.queryForObject("SELECT dispatch_no FROM qa_title_task", Integer.class)).isOne();
        for (int dispatch = 1; dispatch <= 3; dispatch++) {
            fixture.jdbc.update("""
                    UPDATE async_outbox SET publish_state = 'CONFIRMED', confirmed_at = now() - interval '3 minutes'
                    WHERE source_type = 'qa_title' AND dispatch_no = ?
                    """, dispatch);
            var due = expireTitle(tasks);
            assertThat(tasks.recover(due, null, epoch())).isTrue();
            assertThat(tasks.recover(due, null, epoch())).isFalse();
            assertThat(tasks.claim(id, dispatch, epoch())).isEmpty();
        }
        assertThat(tasks.due(10)).isEmpty();
        assertFailedTitle("TITLE_RETRIES_EXHAUSTED", 3);
    }

    @Test
    void failedClaimsAndRecoveryShareOneDispatchBudget() {
        var id = readyTitle();
        var tasks = fixture.context.getBean(QaTitleTasks.class);
        tasks.fail(tasks.claim(id, 1, epoch()).orElseThrow(), true);
        var lost = tasks.claim(id, 2, epoch()).orElseThrow();
        assertThat(tasks.recover(expireTitle(tasks), null, epoch())).isTrue();
        tasks.fail(lost, true);
        tasks.fail(tasks.claim(id, 3, epoch()).orElseThrow(), true);
        assertFailedTitle("TITLE_RETRIES_EXHAUSTED", 3);
    }

    private UUID readyTitle() {
        var session = createDirect(fixture.service);
        var first = ask(session.sessionId(), "解释采样", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "定期记录信号。", List.of());
        return fixture.jdbc.queryForObject("SELECT id FROM qa_title_task", UUID.class);
    }

    private void assertFailedTitle(String code, int attempts) {
        assertThat(fixture.jdbc.queryForObject("SELECT failure_code FROM qa_title_task", String.class))
                .isEqualTo(code);
        assertThat(fixture.jdbc.queryForObject("SELECT count(*) FROM async_outbox WHERE source_type = 'qa_title'",
                Integer.class)).isEqualTo(attempts);
        assertThat(fixture.jdbc.queryForObject("SELECT generated_title FROM qa_session", String.class)).isNull();
    }

    private UUID epoch() {
        return fixture.jdbc.queryForObject("SELECT recovery_epoch FROM async_runtime_state", UUID.class);
    }

    private void setGate(String gate, UUID epoch) {
        fixture.jdbc.update("UPDATE async_runtime_state SET gate_state = ?, recovery_epoch = ?", gate, epoch);
    }

    private QaTitleTasks.Due expireTitle(QaTitleTasks tasks) {
        fixture.jdbc.update("UPDATE qa_title_task SET recover_at = now() - interval '1 second'");
        return tasks.due(10).getFirst();
    }

    @Test
    void createsSessionsAndValidatesOriginsAndOwnership() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot empty = createDirect(service);
        assertThat(empty.origin().type()).isEqualTo("DIRECT");
        assertThat(empty.historyRevision()).isEqualTo("0");
        assertThat(empty.throughSeq()).isEqualTo("0");
        assertThat(empty.messages()).isEmpty();
        assertThat(empty.archivedAt()).isNull();
        assertThat(service.listSessions(OWNER, 1, 20).total()).isZero();
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("DIRECT", COURSE, null, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        assertThatThrownBy(() -> service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, SECTION, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        QaViews.SessionSnapshot course = service.createSession(OWNER,
                new CreateSessionCommand("COURSE", COURSE, null, null));
        assertThat(course.origin().courseId()).isEqualTo(COURSE);
        assertThat(course.origin().titleSnapshots().courseTitle()).isEqualTo("示例课程");
        assertThatThrownBy(() -> service.getSession(OTHER, course.sessionId(), null))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
    }

    @Test
    void acceptsAskWithAttachmentAndPersistsSharedFacts() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot empty = createDirect(service);
        UUID attachment = UUID.randomUUID();
        fixture.attachments.add(empty.sessionId(), attachment, "sample.pdf",
                Instant.now().plusSeconds(3600), true);
        UUID requestId = UUID.randomUUID();
        GenerationBase base = new GenerationBase(null, "0");
        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                empty.sessionId(), new GenerationCommand(requestId, "ASK", "解释低通滤波", List.of(attachment), base, null));
        assertThat(first.sync()).isEqualTo("CURRENT");
        assertThat(first.snapshot()).isNull();
        assertThat(first.historyRevision()).isEqualTo("1");
        assertThat(first.streamUrl()).endsWith("/events");
        QaPorts.NewGeneration generation = fixture.intake.createdFor(empty.sessionId()).getFirst();
        assertThat(generation.orderedContext()).containsExactly(
                QaPorts.MessageRef.user(first.questionVersionId()));
        assertThat(generation.deadline()).isAfter(Instant.now());
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);
        assertThat(fixture.count("qa_answer_version")).isEqualTo(1);
        assertThat(fixture.count("qa_question_attachment")).isEqualTo(1);
        assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
        assertThat(fixture.count("async_outbox")).isEqualTo(1);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT actor_role_snapshot FROM qa_question_activity", String.class))
                .isEqualTo("STUDENT");
        assertThat(fixture.jdbc.queryForObject(
                "SELECT counts_as_student FROM qa_question_activity", Boolean.class)).isTrue();
        assertThat(fixture.events.events()).hasSize(1);
        assertThat(fixture.events.events().getFirst().eventType()).isEqualTo("path_changed");
        assertThat(fixture.intake.activeBySession).containsKey(empty.sessionId());
        QaViews.SessionSnapshot snapshot = service.getSession(OWNER, empty.sessionId(), null);
        assertThat(snapshot.throughSeq()).isEqualTo("1");
        assertThat(snapshot.tailAnswerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(snapshot.activeGeneration()).isNotNull();
        assertThat(snapshot.messages()).hasSize(2);
        var user = (QaViews.UserMessageView) snapshot.messages().getFirst();
        assertThat(user.text()).isEqualTo("解释低通滤波");
        assertThat(user.attachments()).hasSize(1);
        assertThat(user.attachments().getFirst().availability()).isEqualTo("AVAILABLE");
        var assistant = (QaViews.AssistantMessageView) snapshot.messages().get(1);
        assertThat(assistant.status()).isEqualTo("QUEUED");
        assertThat(assistant.parentMessageId()).isEqualTo(first.questionVersionId());
        QaViews.SessionPage page = service.listSessions(OWNER, 1, 20);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items().getFirst().title()).isEqualTo("解释低通滤波");
    }

    @Test
    void replaysAskAndRejectsConflictingOrConcurrentRequests() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        UUID attachment = UUID.randomUUID();
        fixture.attachments.add(session.sessionId(), attachment, "sample.pdf",
                Instant.now().plusSeconds(3600), true);
        UUID requestId = UUID.randomUUID();
        GenerationBase base = new GenerationBase(null, "0");
        QaViews.GenerationAccepted first = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(requestId, "ASK", "解释低通滤波", List.of(attachment), base, null));
        QaViews.GenerationAccepted replay = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(requestId, "ASK", "解释低通滤波", List.of(attachment), base, null));
        assertThat(replay.questionVersionId()).isEqualTo(first.questionVersionId());
        assertThat(replay.answerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(replay.sync()).isEqualTo("CURRENT");
        QaViews.GenerationAccepted canonicalReplay = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, session.sessionId(), new GenerationCommand(requestId, "ASK", "解释低通滤波", List.of(attachment), new GenerationBase(null, "00"), null));
        assertThat(canonicalReplay.answerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(fixture.count("qa_question_version")).isEqualTo(1);
        assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
        assertThat(fixture.count("async_outbox")).isEqualTo(1);
        assertThat(fixture.events.events()).hasSize(1);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "带目标的问题", null, base, first.questionVersionId())))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.details().get("fields")).isEqualTo(List.of("targetMessageId"));
                });
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "EDIT", "带基准的编辑", null, base, first.questionVersionId())))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.details().get("fields")).isEqualTo(List.of("base"));
                });
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, base, first.answerVersionId())))
                .isInstanceOfSatisfying(QaFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.details().get("fields")).isEqualTo(List.of("base"));
                });
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(requestId, "ASK", "另一个问题", List.of(attachment), base, null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "忙时再问", null, new GenerationBase(null, "1"), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("GENERATION_IN_PROGRESS"));
    }

    private UUID seedLongSession(UUID sessionId) {
        UUID tail = null;
        for (int turn = 1; turn <= 22; turn++) {
            var accepted = ask(sessionId, "问题 " + turn, tail, Integer.toString(2 * (turn - 1)));
            tail = accepted.answerVersionId();
            fixture.complete(sessionId, tail, "COMPLETED", null);
            fixture.content.put(tail, null, "回答 " + turn, List.of(citation(tail)));
        }
        return tail;
    }

    @Test
    void pagesByAnswerWithoutChangingActiveBranchOrTruncatingGenerationContext() {
        UUID sessionId = createDirect(fixture.service).sessionId();
        var tail = seedLongSession(sessionId);
        var service = fixture.service;
        var latest = service.getSession(OWNER, sessionId, null);
        assertThat(latest.messages()).hasSize(40);
        assertThat(latest.sourceSummaries()).hasSize(20);
        var first = (QaViews.UserMessageView) latest.messages().getFirst();
        assertThat(first.text()).isEqualTo("问题 3");
        UUID cursor = first.parentMessageId();
        var older = service.getSession(OWNER, sessionId, cursor);
        assertThat(older.tailAnswerVersionId()).isEqualTo(cursor);
        assertThat(older.messages()).hasSize(4);
        assertThat(older.sourceSummaries()).hasSize(2);
        assertThat(((QaViews.UserMessageView) older.messages().getFirst()).parentMessageId()).isNull();
        assertThat(service.getSession(OWNER, sessionId, null).tailAnswerVersionId()).isEqualTo(tail);
        assertThat(fixture.ports.readStreamCursor(OWNER, sessionId).access().historyRevision()).isEqualTo(44);
        assertThatThrownBy(() -> service.getSession(OTHER, sessionId, cursor))
                .isInstanceOfSatisfying(QaFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        assertThatThrownBy(() -> fixture.ports.readStreamCursor(OTHER, sessionId))
                .isInstanceOfSatisfying(QaFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        ask(sessionId, "继续", tail, latest.historyRevision());
        assertThat(fixture.intake.createdFor(sessionId).getLast().orderedContext()).hasSize(45);
    }

    @Test
    void resumesPagedSessionOnAnotherInstanceAfterMissingUsage() {
        var session = createDirect(fixture.service).sessionId();
        seedLongSession(session);
        var tail = fixture.service.getSession(OWNER, session, null);
        var cursor = ((QaViews.UserMessageView) tail.messages().getFirst()).parentMessageId();
        var earlier = fixture.service.getSession(OWNER, session, cursor);
        var writer = new QaPageStreamFixture(fixture);
        try (var original = writer.subscribe(OWNER, session)) {
            original.drain();
            writer.assertCheckpoint(tail);
        }
        try (var other = QaPersistenceIT.Fixture.open(fixture.dataSource, fixture.intake, fixture.activityRoute)) {
            var reader = new QaPageStreamFixture(other);
            var usage = new QaViews.QueryTokenUsage(42L, 3L, 0L, "KNOWN", "KNOWN", "KNOWN");
            other.usage.put(cursor, usage);
            writer.appendUsage(session, cursor, usage);
            try (var resumed = reader.subscribe(OWNER, session)) {
                resumed.drain();
                var recovered = other.service.getSession(OWNER, session, null);
                reader.assertCheckpoint(recovered);
                assertThat(recovered.messages()).hasSize(40);
                assertThat(recovered.historyRevision()).isEqualTo(earlier.historyRevision());
                assertThat(Long.parseLong(recovered.throughSeq()))
                        .isEqualTo(Long.parseLong(earlier.throughSeq()) + 1);
                var refreshed = other.service.getSession(OWNER, session, cursor);
                assertThat(refreshed.messages()).hasSize(4);
                assertThat(refreshed.throughSeq()).isEqualTo(recovered.throughSeq());
                assertThat(((QaViews.AssistantMessageView) refreshed.messages().getLast()).queryTokenUsage())
                        .isEqualTo(usage);
                writer.appendUsage(session, cursor, new QaViews.QueryTokenUsage(
                        43L, 4L, 0L, "KNOWN", "KNOWN", "KNOWN"));
                reader.drainTwice(resumed, session, Long.parseLong(recovered.throughSeq()) + 1);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "FAILED"})
    void followUpUsingStreamTerminalRevisionIsCurrent(String state) {
        UUID session = createDirect(fixture.service).sessionId();
        var first = ask(session, "解释低通滤波", null, "0");
        var events = new QaPageStreamFixture(fixture);
        try (var stream = events.subscribe(OWNER, session)) {
            stream.drain();
            String revision = events.finishAndReadRevision(stream, first.answerVersionId(), state);
            assertThat(revision).isEqualTo(fixture.service.getSession(OWNER, session, null).historyRevision());
            var followUp = ask(session, "请举个例子", first.answerVersionId(), revision);
            assertThat(followUp.sync()).isEqualTo("CURRENT");
            assertThat(followUp.snapshot()).isNull();
        }
    }

    @Test
    void completesAnswerAndAppendsStalePathAskWithRefresh() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        QaViews.GenerationAccepted first = ask(session.sessionId(), "解释低通滤波", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        fixture.content.put(first.answerVersionId(), null, "低通滤波保留低频。",
                List.of(citation(first.answerVersionId())));
        fixture.usage.put(first.answerVersionId(), new QaViews.QueryTokenUsage(30L, 12L, 4L, "KNOWN", "KNOWN", "KNOWN"));
        QaViews.SessionSnapshot completed = service.getSession(OWNER, session.sessionId(), null);
        var assistant = (QaViews.AssistantMessageView) completed.messages().get(1);
        assertThat(assistant.status()).isEqualTo("COMPLETED");
        assertThat(assistant.content()).isEqualTo("低通滤波保留低频。");
        assertThat(assistant.thinking()).isNull();
        assertThat(assistant.queryTokenUsage().inputTokens()).isEqualTo(30L);
        assertThat(completed.activeGeneration()).isNull();
        assertThat(completed.historyRevision()).isEqualTo("2");
        assertThat(completed.sourceSummaries()).hasSize(1);
        QaViews.GenerationAccepted staleAsk = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "旧路径追加", null, new GenerationBase(null, "0"), null));
        assertThat(staleAsk.sync()).isEqualTo("REFRESH_REQUIRED");
        assertThat(staleAsk.snapshot()).isNotNull();
        assertThat(staleAsk.snapshot().messages()).hasSize(4);
        assertThat(staleAsk.snapshot().activeGeneration().answerVersionId())
                .isEqualTo(staleAsk.answerVersionId());
        assertThat(fixture.intake.createdFor(session.sessionId()).getLast().orderedContext())
                .containsExactly(QaPorts.MessageRef.user(first.questionVersionId()),
                        QaPorts.MessageRef.assistant(first.answerVersionId()),
                        QaPorts.MessageRef.user(staleAsk.questionVersionId()));
        fixture.complete(session.sessionId(), staleAsk.answerVersionId(), "COMPLETED", null);
    }

    @Test
    void editsRegeneratesAndExcludesFailedOutputFromNextContext() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        QaViews.GenerationAccepted first = ask(session.sessionId(), "解释低通滤波", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        UUID firstQuestion = first.questionVersionId();
        QaViews.GenerationAccepted edited = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "EDIT", "编辑后的问题", null, null, firstQuestion));
        assertThat(edited.snapshot().messages()).hasSize(2);
        assertThat(edited.snapshot().siblings()).anySatisfy(sibling -> {
            assertThat(sibling.siblingIds()).contains(firstQuestion, edited.questionVersionId());
            assertThat(sibling.siblingIds().get(sibling.selectedIndex()))
                    .isEqualTo(edited.questionVersionId());
        });
        assertThat(fixture.jdbc.queryForObject(
                "SELECT version_no FROM qa_question_version WHERE id = ?", Integer.class,
                edited.questionVersionId())).isEqualTo(2);
        assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
        fixture.complete(session.sessionId(), edited.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted regenerated = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, session.sessionId(), new GenerationCommand(UUID.randomUUID(), "REGENERATE", null, null, null, edited.answerVersionId()));
        assertThat(regenerated.questionVersionId()).isEqualTo(edited.questionVersionId());
        assertThat(regenerated.snapshot().messages()).hasSize(2);
        assertThat(regenerated.snapshot().siblings()).anySatisfy(sibling -> {
            assertThat(sibling.siblingIds()).contains(edited.answerVersionId(),
                    regenerated.answerVersionId());
            assertThat(sibling.siblingIds().get(sibling.selectedIndex()))
                    .isEqualTo(regenerated.answerVersionId());
        });
        assertThat(fixture.count("qa_question_activity")).isEqualTo(1);
        fixture.complete(session.sessionId(), regenerated.answerVersionId(), "FAILED",
                "MODEL_FAILURE");
        QaViews.GenerationAccepted afterFailure = service.acceptGeneration(OWNER,
                AccessLevel.STUDENT, session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "失败后继续问", null, new GenerationBase(regenerated.answerVersionId(), String.valueOf(fixture.sessionRevision(session.sessionId()))), null));
        assertThat(afterFailure.sync()).isEqualTo("CURRENT");
        assertThat(fixture.intake.createdFor(session.sessionId()).getLast().orderedContext())
                .containsExactly(QaPorts.MessageRef.user(edited.questionVersionId()),
                        QaPorts.MessageRef.user(afterFailure.questionVersionId()));
        assertThat(fixture.jdbc.queryForObject(
                "SELECT state FROM qa_answer_version WHERE id = ?", String.class,
                regenerated.answerVersionId())).isEqualTo("FAILED");
        fixture.complete(session.sessionId(), afterFailure.answerVersionId(), "COMPLETED", null);
        QaViews.SessionSnapshot historical = service.getSession(OWNER, session.sessionId(),
                first.answerVersionId());
        assertThat(historical.tailAnswerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(historical.messages()).hasSize(2);
        assertThat(service.getSession(OWNER, session.sessionId(), null).tailAnswerVersionId())
                .isEqualTo(afterFailure.answerVersionId());
    }

    @Test
    void activatesVersionsAndDeletesUserMessageWithDescendants() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        QaViews.GenerationAccepted first = ask(session.sessionId(), "第一问", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        QaViews.GenerationAccepted second = service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "第二问", null, new GenerationBase(first.answerVersionId(), "2"), null));
        fixture.complete(session.sessionId(), second.answerVersionId(), "COMPLETED", null);
        long revision = fixture.sessionRevision(session.sessionId());
        assertThatThrownBy(() -> service.activateAnswer(OWNER, session.sessionId(),
                first.answerVersionId(), String.valueOf(revision - 1)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("HISTORY_CHANGED"));
        QaViews.SessionSnapshot activated = service.activateAnswer(OWNER, session.sessionId(),
                first.answerVersionId(), String.valueOf(revision));
        assertThat(activated.historyRevision()).isEqualTo(String.valueOf(revision + 1));
        assertThat(activated.messages()).hasSize(2);
        assertThat(activated.tailAnswerVersionId()).isEqualTo(first.answerVersionId());
        assertThat(service.activateAnswer(OWNER, session.sessionId(), first.answerVersionId(), "0")
                .historyRevision()).isEqualTo(String.valueOf(revision + 1));
        assertThatThrownBy(() -> service.deleteMessage(OWNER, session.sessionId(),
                second.answerVersionId(), String.valueOf(fixture.sessionRevision(session.sessionId()))))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(422));
        long beforeDelete = fixture.sessionRevision(session.sessionId());
        assertThatThrownBy(() -> service.deleteMessage(OWNER, session.sessionId(),
                second.questionVersionId(), String.valueOf(beforeDelete - 1)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("HISTORY_CHANGED"));
        QaViews.SessionSnapshot afterDelete = service.deleteMessage(OWNER, session.sessionId(),
                second.questionVersionId(), String.valueOf(beforeDelete));
        assertThat(afterDelete.messages()).hasSize(2);
        assertThat(afterDelete.messages().get(1).messageId()).isEqualTo(first.answerVersionId());
        assertThat(fixture.sessionRevision(session.sessionId())).isEqualTo(beforeDelete + 1);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT last_message_delete_revision FROM qa_session WHERE id = ?", Long.class,
                session.sessionId())).isEqualTo(beforeDelete + 1);
        assertThat(service.deleteMessage(OWNER, session.sessionId(), second.questionVersionId(), "0")
                .historyRevision()).isEqualTo(afterDelete.historyRevision());
    }

    @Test
    void bindsFeedbackEvidenceAndRetainsItAfterSessionDeletion() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        QaViews.GenerationAccepted first = ask(session.sessionId(), "第一问", null, "0");
        UUID citationId = UUID.randomUUID();
        fixture.content.put(first.answerVersionId(), null, "第一答",
                List.of(citation(first.answerVersionId(), citationId)));
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        UUID feedbackId = UUID.randomUUID();
        fixture.authorizer.allow(feedbackId, OWNER);
        QaPorts.EvidenceBinding binding = fixture.bind(feedbackId, OWNER, "answer",
                first.answerVersionId());
        assertThat(binding.questionVersionId()).isEqualTo(first.questionVersionId());
        assertThat(binding.citationIds()).containsExactly(citationId);
        assertThat(fixture.feedback.readFeedbackEvidence(feedbackId, OWNER).questionText())
                .isEqualTo("第一问");
        QaViews.ReadOnlyEvidence restricted = fixture.feedback.readFeedbackEvidence(feedbackId,
                OTHER);
        assertThat(restricted.contentAuthorized()).isFalse();
        assertThat(restricted.questionText()).isNull();
        QaSessionService.SessionDeletion deletion = service.deleteSession(OWNER,
                session.sessionId());
        assertThat(deletion.confirmation()).isEqualTo("CONFIRMED");
        assertThat(deletion.recoveryOperationId()).isNotNull();
        QaSessionService.SessionDeletion repeatedDeletion = service.deleteSession(OWNER,
                session.sessionId());
        assertThat(repeatedDeletion.confirmation()).isEqualTo("CONFIRMED");
        assertThat(repeatedDeletion.recoveryOperationId())
                .isEqualTo(deletion.recoveryOperationId());
        assertThatThrownBy(() -> service.getSession(OWNER, session.sessionId(), null))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
        assertThat(fixture.feedback.readFeedbackEvidence(feedbackId, OWNER).questionText())
                .isEqualTo("第一问");
        assertThatThrownBy(() -> fixture.bind(UUID.randomUUID(), OWNER, "answer",
                first.answerVersionId()))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_DELETED"));
    }

    @Test
    void archivesOnInvalidDependencyAndRollsBackUnknownAndIntakeFailures() {
        QaSessionService service = fixture.service;
        QaViews.SessionSnapshot session = createDirect(service);
        QaViews.GenerationAccepted first = ask(session.sessionId(), "可归档问题", null, "0");
        fixture.complete(session.sessionId(), first.answerVersionId(), "COMPLETED", null);
        int createdBefore = fixture.intake.createdFor(session.sessionId()).size();
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID, "SOURCE_EXPIRED");
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "续作", null, new GenerationBase(first.answerVersionId(), "2"), null)))
                .isInstanceOfSatisfying(QaArchivedFailure.class,
                        failure -> assertThat(failure.snapshot().archivedAt()).isNotNull());
        assertThat(fixture.intake.createdFor(session.sessionId())).hasSize(createdBefore);
        QaViews.SessionSnapshot archived = service.getSession(OWNER, session.sessionId(), null);
        assertThat(archived.archiveReason()).isEqualTo("SOURCE_EXPIRED");
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                session.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "再次续作", null, new GenerationBase(first.answerVersionId(), "3"), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        fixture.dependencies.result = QaPorts.DependencyResult.valid();

        QaViews.SessionSnapshot second = createDirect(service);
        QaViews.GenerationAccepted secondAsk = ask(second.sessionId(), "未知依赖问题", null, "0");
        fixture.complete(second.sessionId(), secondAsk.answerVersionId(), "COMPLETED", null);
        fixture.dependencies.result = new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE, null);
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                second.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "未知续作", null, new GenerationBase(secondAsk.answerVersionId(), "2"), null)))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        assertThat(service.getSession(OWNER, second.sessionId(), null).archivedAt()).isNull();
        fixture.dependencies.result = QaPorts.DependencyResult.valid();
        int questionsBefore = fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_version WHERE session_id = ?", Integer.class,
                second.sessionId());
        int outboxBefore = fixture.count("async_outbox");
        fixture.intake.failNextCreate = new IllegalStateException("model slice unavailable");
        assertThatThrownBy(() -> service.acceptGeneration(OWNER, AccessLevel.STUDENT,
                second.sessionId(), new GenerationCommand(UUID.randomUUID(), "ASK", "会失败的问题", null, new GenerationBase(secondAsk.answerVersionId(), "2"), null)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(fixture.jdbc.queryForObject(
                "SELECT count(*) FROM qa_question_version WHERE session_id = ?", Integer.class,
                second.sessionId())).isEqualTo(questionsBefore);
        assertThat(fixture.count("async_outbox")).isEqualTo(outboxBefore);
        assertThat(service.getSession(OWNER, second.sessionId(), null).activeGeneration()).isNull();
    }

    private QaViews.SessionSnapshot createDirect(QaSessionService service) {
        return service.createSession(OWNER, new CreateSessionCommand("DIRECT", null, null, null));
    }

    private QaViews.GenerationAccepted ask(UUID sessionId, String text, UUID tail, String revision) {
        return fixture.service.acceptGeneration(OWNER, AccessLevel.STUDENT, sessionId,
                new GenerationCommand(UUID.randomUUID(), "ASK", text, null, new GenerationBase(tail, revision), null));
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId) {
        return citation(answerVersionId, UUID.randomUUID());
    }

    private QaPorts.CitationRecord citation(UUID answerVersionId, UUID citationId) {
        return new QaPorts.CitationRecord(citationId, answerVersionId, UUID.fromString("00000000-0000-4000-8000-0000000000b1"), UUID.fromString("00000000-0000-4000-8000-0000000000b2"), UUID.fromString("00000000-0000-4000-8000-0000000000b3"), "数据结构", "ds.pdf", "示例课程", List.of(new QaPorts.Locator("PAGE/p=3", null, null)), "AVAILABLE", 1);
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
