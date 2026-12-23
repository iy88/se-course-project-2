package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.notification.NotificationRegistrationService;
import io.github.iy88.project2.notification.NotificationViews;
import io.github.iy88.project2.qa.QaFeedbackService;
import io.github.iy88.project2.qa.QaPorts;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * End-to-end feedback bridge against a disposable PostgreSQL database: real QA and feedback
 * services, real notification persistence, and the production adapter configuration.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class FeedbackQaBridgeIT {
    private static final String QUESTION = "  解释低通滤波\n第二行  ";
    private static final String ANSWER = "频谱分解见课程讲义。\n[cite:1,3]\n\n补充说明。";
    private static final Set<String> EVIDENCE_KEYS = Set.of("versionId", "targetType", "targetId",
            "label", "fileId", "relatedMaterials", "questionVersionId", "answerVersionId",
            "citationId", "text");

    private static Set<String> withCitationOrdinal() {
        var keys = new java.util.HashSet<>(EVIDENCE_KEYS);
        keys.add("ordinal");
        return keys;
    }

    private AdminSettings admin;
    private String database;
    private JdbcTemplate adminJdbc;
    private Fixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_feedback_bridge_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
        try {
            assertThat(Flyway.configure().dataSource(source).defaultSchema("public").load()
                    .migrate().migrationsExecuted).isPositive();
            fixture = Fixture.open(source);
        } catch (Throwable failure) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
            throw failure;
        }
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
    void submitsMinimalEvidenceAndWiresNotificationsForTheFullLifecycle() throws Exception {
        Fixture f = fixture;
        UUID student = UUID.randomUUID();
        UUID admin1 = UUID.randomUUID();
        UUID admin2 = UUID.randomUUID();
        UUID admin3 = UUID.randomUUID();
        f.admins.active.addAll(List.of(admin1, admin2, admin3));
        f.eligibility.eligible.addAll(List.of(admin1, admin2, admin3));
        f.actors.put(student, "学生", "student");
        f.actors.put(admin1, "管理员一", "admin");
        f.actors.put(admin2, "管理员二", "admin");
        f.actors.put(admin3, "管理员三", "admin");
        verifyProductionBeans(f);
        QaSeed seed = f.seed(student, QUESTION, ANSWER, 2, "COMPLETED");
        UUID feedbackId = verifyAnswerSubmission(f, student, seed);
        verifyHandlerEvidenceProjections(f, student, seed, admin1, admin2, feedbackId);
        verifyInvalidTargetsRejected(f, student);
        verifyNotificationsDisputeAndReview(f, student, admin1, admin2, admin3, feedbackId);
        verifyStoppedAdministratorFallback(f, student, admin1, admin2, admin3, feedbackId);
    }

    private static void verifyProductionBeans(Fixture f) {
        assertThat(f.context.getBean(QaPorts.FeedbackEvidencePort.class))
                .isInstanceOf(QaFeedbackService.class);
        assertThat(f.context.getBean(QaFeedbackEvidence.class)).isNotNull()
                .isNotSameAs(f.context.getBean(QaPorts.FeedbackEvidencePort.class));
        assertThat(f.context.getBean(QaPorts.FeedbackAuthorizer.class)).isNotNull();
        assertThat(f.context.getBean(NotificationRegistration.class))
                .isInstanceOf(NotificationRegistrationService.class);
    }

    private static UUID verifyAnswerSubmission(Fixture f, UUID student, QaSeed seed) {
        var answerRequest = new FeedbackCommands.SubmitFeedback("answer", seed.answer(),
                "answer_error", "答案错误", null, null, List.of());
        var receipt = f.submissions().submit(student, AccessLevel.STUDENT, "answer-key",
                answerRequest);
        assertThat(receipt.stage()).isEqualTo("pending");
        assertThat(receipt.assignee()).isNull();
        assertThat(receipt.transferReason()).isEqualTo("ADMIN_QUEUE");
        UUID feedbackId = receipt.feedbackId();
        assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence WHERE feedback_id = ?",
                feedbackId)).isOne();
        assertThat(f.jdbc.queryForObject("SELECT qa_answer_version_id FROM public.feedback "
                + "WHERE feedback_id = ?", UUID.class, feedbackId)).isEqualTo(seed.answer());

        assertThat(f.submissions().submit(student, AccessLevel.STUDENT, "answer-key", answerRequest))
                .isEqualTo(receipt);
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT, "answer-key",
                new FeedbackCommands.SubmitFeedback("answer", seed.answer(), "answer_error",
                        "另一段说明", null, null, List.of())))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                });
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT,
                "answer-key-other", answerRequest))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("FB-4409");
                    assertThat(failure.details().get("existingFeedbackId")).isEqualTo(feedbackId);
                    assertThat(failure.details().get("existingStage")).isEqualTo("pending");
                    assertThat(failure.getMessage()).contains("异议");
                });
        assertThat(f.count("SELECT count(*) FROM public.feedback WHERE qa_answer_version_id = ?",
                seed.answer())).isOne();
        assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence WHERE answer_version_id = ?",
                seed.answer())).isOne();
        return feedbackId;
    }

    private static void verifyInboxReason(Fixture f, UUID admin, UUID feedbackId, boolean assigned) {
        assertThat(f.queries().inbox(admin, AccessLevel.ADMIN, null, 1, 20).items())
                .filteredOn(item -> item.feedbackId().equals(feedbackId))
                .singleElement().satisfies(item -> {
                    assertThat(item.hasAssignee()).isEqualTo(assigned);
                    assertThat(item.transferReason()).isEqualTo("ADMIN_QUEUE");
                });
    }

    private static void verifyEvidenceKeys(JsonNode handlerJson, QaSeed seed) {
        for (JsonNode item : handlerJson.get("evidence")) {
            if ("citation".equals(item.path("targetType").asText())) {
                assertThat(keys(item)).isSubsetOf(withCitationOrdinal());
                int expected = item.path("citationId").asText().equals(seed.citations().get(0).citationId().toString())
                        ? 1 : 3;
                assertThat(item.path("ordinal").asInt()).isEqualTo(expected);
            } else {
                assertThat(keys(item)).isSubsetOf(EVIDENCE_KEYS);
            }
        }
    }

    private static void verifyHandlerEvidenceProjections(Fixture f, UUID student, QaSeed seed,
            UUID admin1, UUID admin2, UUID feedbackId) throws Exception {
        CitationSeed secondCitation = seed.citations().get(1);
        var citationRequest = new FeedbackCommands.SubmitFeedback("citation",
                secondCitation.citationId(), "citation_issue", "引用有误", null, null, List.of());
        var citationReceipt = f.submissions().submit(student, AccessLevel.STUDENT, "citation-key",
                citationRequest);
        UUID citationFeedbackId = citationReceipt.feedbackId();
        String storedCitations = f.jdbc.queryForObject("SELECT citation_ids::text FROM "
                + "public.qa_feedback_evidence WHERE feedback_id = ?", String.class, citationFeedbackId);
        assertThat(storedCitations).contains(secondCitation.citationId().toString())
                .doesNotContain(seed.citations().get(0).citationId().toString());

        assertThat(f.queries().inbox(admin1, AccessLevel.ADMIN, null, 1, 20).items())
                .extracting(FeedbackViews.FeedbackInboxItem::feedbackId)
                .contains(feedbackId, citationFeedbackId);
        var submitted = (FeedbackViews.StudentFeedbackDetail) f.queries().detail(student,
                AccessLevel.STUDENT, feedbackId);
        assertThat(submitted.qaContext().question()).isEqualTo(QUESTION);
        assertThat(submitted.qaContext().answerVersion()).isOne();
        assertThat(submitted.qaContext().sessionId()).isEqualTo(seed.session());
        assertThat(submitted.qaContext().citations()).extracting(FeedbackViews.FeedbackSource::ordinal)
                .containsExactly(1, 3);
        var targeted = (FeedbackViews.StudentFeedbackDetail) f.queries().detail(student,
                AccessLevel.STUDENT, citationFeedbackId);
        assertThat(targeted.qaContext().citations()).singleElement().satisfies(source -> {
            assertThat(source.ordinal()).isEqualTo(3);
            assertThat(source.courseTitleSnapshot()).isEqualTo("示例课程");
            assertThat(source.fileNameSnapshot()).isEqualTo("notes.pdf");
            assertThat(source.locators().getFirst().unitRef()).isEqualTo("PAGE/p=3");
        });
        assertThat(f.qaPort().ownerContext(feedbackId, admin1)).isEmpty();
        assertThat(f.queries().detail(admin1, AccessLevel.ADMIN, feedbackId))
                .isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
        assertThat(f.authorizer().canReadEvidence(feedbackId, admin1)).isFalse();
        assertThatThrownBy(() -> f.bridge().readFeedbackEvidence(feedbackId, admin1))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FB-4403");
                });
        assertThat(f.qaPort().readFeedbackEvidence(feedbackId, admin1).contentAuthorized()).isFalse();

        verifyInboxReason(f, admin1, feedbackId, false);
        var takeover = f.handling().assign(admin1, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("take_over", "ADMIN_QUEUE", 1L, null));
        verifyInboxReason(f, admin1, feedbackId, true);
        assertThat(takeover.assignee().id()).isEqualTo(admin1);
        assertThat(f.authorizer().canReadEvidence(feedbackId, admin1)).isTrue();
        var detail = (FeedbackViews.HandlerFeedbackDetail) f.queries().detail(admin1,
                AccessLevel.ADMIN, feedbackId);
        assertThat(detail.evidence()).hasSize(4);
        var question = detail.evidence().stream().filter(FeedbackViews.QuestionEvidence.class::isInstance)
                .map(FeedbackViews.QuestionEvidence.class::cast).findFirst().orElseThrow();
        assertThat(question.versionId()).isEqualTo(seed.question());
        assertThat(question.targetType()).isEqualTo("question");
        assertThat(question.targetId()).isEqualTo(seed.question());
        assertThat(question.relatedMaterials()).isEmpty();
        var answer = detail.evidence().stream().filter(FeedbackViews.AnswerEvidence.class::isInstance)
                .map(FeedbackViews.AnswerEvidence.class::cast).findFirst().orElseThrow();
        assertThat(answer.versionId()).isEqualTo(seed.answer());
        assertThat(answer.targetType()).isEqualTo("answer");
        assertThat(answer.targetId()).isEqualTo(seed.answer());
        assertThat(answer.relatedMaterials()).isEmpty();
        assertThat(detail.evidence().stream().filter(FeedbackViews.CitationEvidence.class::isInstance)
                .map(FeedbackViews.CitationEvidence.class::cast).map(FeedbackViews.CitationEvidence::targetId))
                .containsExactlyInAnyOrder(seed.citations().get(0).citationId(),
                        seed.citations().get(1).citationId());

        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        JsonNode handlerJson = mapper.valueToTree(detail);
        assertThat(mapper.writeValueAsString(detail)).doesNotContain("内部思考", "先核对定义",
                "系统通知");
        verifyEvidenceKeys(handlerJson, seed);
        assertThat(keys(handlerJson)).doesNotContain("thinking", "planning", "attachments",
                "objectKey", "putUrl", "sources", "context", "sessionId");
        var projection = f.qaPort().readFeedbackEvidence(feedbackId, admin1);
        assertThat(projection.contentAuthorized()).isTrue();
        assertThat(projection.questionVersionId()).isEqualTo(seed.question());
        assertThat(projection.answerVersionId()).isEqualTo(seed.answer());
        assertThat(projection.questionText()).isEqualTo(QUESTION);
        assertThat(projection.content()).isEqualTo(ANSWER);
        assertThat(projection.citationIds()).containsExactlyInAnyOrder(
            seed.citations().get(0).citationId(), seed.citations().get(1).citationId());
        assertThat(projection.citations()).extracting(citation -> citation.citationId())
                .containsExactlyInAnyOrder(seed.citations().get(0).citationId(),
                        seed.citations().get(1).citationId());
        JsonNode projectionJson = mapper.valueToTree(projection);
        assertThat(keys(projectionJson)).contains("contentAuthorized", "evidenceCount",
                "questionVersionId", "answerVersionId", "citationIds", "questionText", "content",
                "citations");
        assertThat(mapper.writeValueAsString(projection)).doesNotContain("内部思考", "先核对定义",
                "系统通知");
        assertThat(keys(projectionJson)).doesNotContain("thinking", "planning", "attachments",
                "objectKey", "putUrl", "sources", "context", "sessionId");

        f.handling().assign(admin2, AccessLevel.ADMIN, citationFeedbackId,
                new FeedbackCommands.Assignment("take_over", "接手引用", 1L, null));
        var citationDetail = (FeedbackViews.HandlerFeedbackDetail) f.queries().detail(admin2,
                AccessLevel.ADMIN, citationFeedbackId);
        assertThat(citationDetail.evidence()).hasSize(3);
        String citationJson = mapper.writeValueAsString(citationDetail);
        assertThat(citationJson).doesNotContain(seed.citations().get(0).citationId().toString(),
                "内部思考", "先核对定义", "系统通知");
    }

    private static void verifyInvalidTargetsRejected(Fixture f, UUID student) {
        QaSeed running = f.seed(student, "运行中问题", "未完成", 0, "RUNNING");
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT, "running-key",
                new FeedbackCommands.SubmitFeedback("answer", running.answer(), "answer_error",
                        "答案错误", null, null, List.of())))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("FB-4401");
                });
        UUID otherStudent = UUID.randomUUID();
        QaSeed hidden = f.seed(otherStudent, "他人问题", "他人回答", 0, "COMPLETED");
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT, "hidden-key",
                new FeedbackCommands.SubmitFeedback("answer", hidden.answer(), "answer_error",
                        "答案错误", null, null, List.of())))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FB-4404");
                });
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT, "missing-key",
                new FeedbackCommands.SubmitFeedback("citation", UUID.randomUUID(), "citation_issue",
                        "引用有误", null, null, List.of())))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FB-4404");
                });
        assertThat(f.count("SELECT count(*) FROM public.feedback WHERE qa_answer_version_id = ?",
                running.answer())).isZero();
        assertThat(f.count("SELECT count(*) FROM public.feedback WHERE qa_answer_version_id = ?",
                hidden.answer())).isZero();
    }

    private static void verifyNotificationsDisputeAndReview(Fixture f, UUID student,
            UUID admin1, UUID admin2, UUID admin3, UUID feedbackId) {
        var accepted = f.handling().accept(admin1, AccessLevel.ADMIN, feedbackId, null);
        int outboxBeforeConflict = f.count(
                "SELECT count(*) FROM public.notification_outbox WHERE subject_id = ?", feedbackId);
        assertThatThrownBy(() -> f.handling().conclude(admin1, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Conclusion("结果", "依据", false, accepted.revision() - 1)))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("FB-4413");
                });
        assertThat(f.count("SELECT count(*) FROM public.notification_outbox WHERE subject_id = ?",
                feedbackId)).isEqualTo(outboxBeforeConflict);
        f.handling().conclude(admin1, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Conclusion("已解释", "引用讲义", false, accepted.revision()));
        UUID replyIntent = f.outbox(feedbackId, "conclusion:" + f.revision(feedbackId));
        f.deliver(replyIntent, 1);
        NotificationViews.SiteNotification replied = f.notification(student, feedbackId,
                NotificationEvents.FEEDBACK_REPLIED);
        assertThat(replied.subjectType()).isEqualTo(NotificationEvents.FEEDBACK);
        assertThat(replied.subjectId()).isEqualTo(feedbackId);
        assertThat(replied.summary()).isEqualTo("你的反馈已回复");
        assertThat(replied.readAt()).isNull();
        var read = f.notifications().markRead(student, replied.notificationId());
        var readAgain = f.notifications().markRead(student, replied.notificationId());
        assertThat(readAgain.readAt()).isEqualTo(read.readAt());
        f.deliver(replyIntent, 1);
        assertThat(f.notification(student, feedbackId, NotificationEvents.FEEDBACK_REPLIED).readAt())
                .isEqualTo(read.readAt());
        assertThat(f.count("SELECT count(*) FROM public.notification WHERE recipient_id = ? "
                + "AND summary = '你的反馈已回复'", student)).isEqualTo(1);

        f.handling().dispute(student, AccessLevel.STUDENT, feedbackId,
                new FeedbackCommands.Dispute("仍不清楚"));
        assertThat(f.authorizer().canReadEvidence(feedbackId, admin1)).isFalse();
        assertThatThrownBy(() -> f.bridge().readFeedbackEvidence(feedbackId, admin1))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FB-4403");
                });
        assertThat(f.queries().detail(admin1, AccessLevel.ADMIN, feedbackId))
                .isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
        assertThatThrownBy(() -> f.queries().detail(admin1, AccessLevel.TEACHER, feedbackId))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FB-4404");
                });
        UUID disputeIntent = f.outbox(feedbackId, "dispute:" + f.revision(feedbackId));
        f.deliver(disputeIntent, 1);
        for (UUID adminId : List.of(admin1, admin2, admin3)) {
            NotificationViews.SiteNotification disputed = f.notification(adminId, feedbackId,
                    NotificationEvents.FEEDBACK_DISPUTED);
            assertThat(disputed.subjectId()).isEqualTo(feedbackId);
            assertThat(disputed.summary()).isEqualTo("有反馈异议等待管理员处理");
        }
        long afterDisputeRevision = f.revision(feedbackId);
        f.handling().assign(admin2, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("take_over", "复核接手", afterDisputeRevision, null));
        f.handling().conclude(admin2, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Conclusion("复核结论", "复核依据", false, f.revision(feedbackId)));
        UUID reviewIntent = f.outbox(feedbackId, "conclusion:" + f.revision(feedbackId));
        assertThat(reviewIntent).isNotEqualTo(replyIntent);
        f.deliver(reviewIntent, 1);
        var studentNotifications = f.notifications().list(student, false, 1, 100).items();
        assertThat(studentNotifications.stream()
                .filter(item -> item.notificationId().equals(replied.notificationId()))
                .findFirst().orElseThrow().readAt()).isEqualTo(read.readAt());
        assertThat(studentNotifications.stream()
                .filter(item -> item.subjectId().equals(feedbackId)
                        && item.eventType().equals(NotificationEvents.FEEDBACK_REPLIED)).count())
                .isEqualTo(2);
        var reassigned = f.handling().assign(admin2, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("reassign", "转派复核", f.revision(feedbackId),
                        admin3));
        assertThat(reassigned.assignee().id()).isEqualTo(admin3);
        assertThat(f.authorizer().canReadEvidence(feedbackId, admin2)).isFalse();
        assertThatThrownBy(() -> f.bridge().readFeedbackEvidence(feedbackId, admin2))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FB-4403");
                });
        assertThat(f.queries().detail(admin2, AccessLevel.ADMIN, feedbackId))
                .isInstanceOf(FeedbackViews.AdminFeedbackDetail.class);
    }

    private static void verifyStoppedAdministratorFallback(Fixture f, UUID student,
            UUID admin1, UUID admin2, UUID admin3, UUID feedbackId) {
        f.admins.active.remove(admin3);
        f.eligibility.eligible.remove(admin3);
        assertThat(f.authorizer().canReadEvidence(feedbackId, admin3)).isFalse();
        assertThatThrownBy(() -> f.bridge().readFeedbackEvidence(feedbackId, admin3))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FB-4403");
                });
        assertThatThrownBy(() -> f.queries().detail(admin3, AccessLevel.ADMIN, feedbackId))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FB-4404");
                });
        f.admins.active.add(admin3);
        f.admins.unavailable = true;
        assertThatThrownBy(() -> f.queries().detail(admin3, AccessLevel.ADMIN, feedbackId))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("FB-4503");
                });
        f.admins.unavailable = false;

        QaSeed stopped = f.seed(student, "停权兜底", "处理中的回答", 1, "COMPLETED");
        var stoppedReceipt = f.submissions().submit(student, AccessLevel.STUDENT, "stopped-key",
                new FeedbackCommands.SubmitFeedback("answer", stopped.answer(), "answer_error",
                        "答案错误", null, null, List.of()));
        var stoppedTakeover = f.handling().assign(admin1, AccessLevel.ADMIN,
                stoppedReceipt.feedbackId(), new FeedbackCommands.Assignment("take_over", "接手",
                        stoppedReceipt.revision(), null));
        f.handling().accept(admin1, AccessLevel.ADMIN, stoppedReceipt.feedbackId(),
                stoppedTakeover.revision());
        long stoppedRevision = f.revision(stoppedReceipt.feedbackId());
        f.admins.active.remove(admin1);
        f.eligibility.eligible.remove(admin1);
        assertThat(f.handling().reevaluateAssigneeEligibility(admin1, Instant.now())).isOne();
        assertThat(f.jdbc.queryForObject("SELECT assignee_id FROM public.feedback WHERE feedback_id = ?",
                UUID.class, stoppedReceipt.feedbackId())).isNull();
        assertThat(f.jdbc.queryForObject("SELECT transfer_reason FROM public.feedback WHERE feedback_id = ?",
                String.class, stoppedReceipt.feedbackId())).isEqualTo("NO_ELIGIBLE_MAINTAINER");
        assertThat(f.revision(stoppedReceipt.feedbackId())).isEqualTo(stoppedRevision + 1);
        assertThat(f.handling().reevaluateAssigneeEligibility(admin1, Instant.now())).isZero();
        UUID fallbackIntent = f.outbox(stoppedReceipt.feedbackId(),
                "assignment:" + f.revision(stoppedReceipt.feedbackId()));
        assertThat(f.recipients(fallbackIntent)).containsExactlyInAnyOrder(admin2, admin3);
    }

    @Test
    void serializesDeleteArchiveAndRollsBackFailedNotificationRegistration() throws Exception {
        Fixture f = fixture;
        UUID student = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        f.admins.active.add(admin);
        f.eligibility.eligible.add(admin);
        f.actors.put(student, "学生", "student");
        f.actors.put(admin, "管理员", "admin");
        verifyBindBeforeDelete(f, student, admin);
        verifyDeleteFirstRejected(f, student);
        verifyArchiveRejectsNewFeedback(f, student, admin);
        verifyFailedNotificationRollsBack(f, student, admin);
    }

    private static void verifyBindBeforeDelete(Fixture f, UUID student, UUID admin) throws Exception {
        QaSeed bindFirst = f.seed(student, "先绑定后删除", "仍保留的回答", 1, "COMPLETED");
        var bindRequest = new FeedbackCommands.SubmitFeedback("answer", bindFirst.answer(),
                "answer_error", "答案错误", null, null, List.of());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        f.reader.pauseOnCitationsByAnswer(entered, release);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<FeedbackViews.FeedbackSubmitResult> submitted = pool.submit(
                    () -> f.submissions().submit(student, AccessLevel.STUDENT, "bind-first",
                            bindRequest));
            assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
            Future<Integer> deleted = pool.submit(() -> f.jdbc.update(
                    "UPDATE public.qa_session SET deleted_at = clock_timestamp(), "
                            + "history_revision = history_revision + 1 WHERE id = ?",
                    bindFirst.session()));
            f.awaitBlockedLockedUpdate("UPDATE public.qa_session%");
            release.countDown();
            var receipt = submitted.get(15, TimeUnit.SECONDS);
            assertThat(deleted.get(15, TimeUnit.SECONDS)).isOne();
            assertThat(f.count("SELECT count(*) FROM public.feedback WHERE feedback_id = ?",
                    receipt.feedbackId())).isOne();
            assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence WHERE feedback_id = ?",
                    receipt.feedbackId())).isOne();
            assertThat(f.jdbc.queryForObject("SELECT deleted_at FROM public.qa_session WHERE id = ?",
                    Timestamp.class, bindFirst.session())).isNotNull();
            assertThat(f.submissions().submit(student, AccessLevel.STUDENT, "bind-first", bindRequest))
                    .isEqualTo(receipt);
            int feedbackBefore = f.count("SELECT count(*) FROM public.feedback");
            int evidenceBefore = f.count("SELECT count(*) FROM public.qa_feedback_evidence");
            assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT,
                    "after-delete", new FeedbackCommands.SubmitFeedback("answer", bindFirst.answer(),
                            "answer_error", "新反馈", null, null, List.of())))
                    .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                        assertThat(failure.status()).isEqualTo(409);
                        assertThat(failure.code()).isEqualTo("FB-4412");
                    });
            assertThat(f.count("SELECT count(*) FROM public.feedback")).isEqualTo(feedbackBefore);
            assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence"))
                    .isEqualTo(evidenceBefore);
            f.handling().assign(admin, AccessLevel.ADMIN, receipt.feedbackId(),
                    new FeedbackCommands.Assignment("take_over", "接手", receipt.revision(), null));
            var detail = (FeedbackViews.HandlerFeedbackDetail) f.queries().detail(admin,
                    AccessLevel.ADMIN, receipt.feedbackId());
            assertThat(detail.evidence()).isNotEmpty();
            var retained = detail.evidence().stream().filter(FeedbackViews.AnswerEvidence.class::isInstance)
                    .map(FeedbackViews.AnswerEvidence.class::cast).findFirst().orElseThrow();
            assertThat(retained.versionId()).isEqualTo(bindFirst.answer());
            assertThat(retained.targetId()).isEqualTo(bindFirst.answer());
            assertThat(f.qaPort().ownerContext(receipt.feedbackId(), student)).isEmpty();
            var retainedProjection = f.qaPort().readFeedbackEvidence(receipt.feedbackId(), admin);
            assertThat(retainedProjection.questionText()).isEqualTo("先绑定后删除");
            assertThat(retainedProjection.content()).isEqualTo("仍保留的回答");
        } finally {
            f.reader.clearPause();
            pool.shutdownNow();
        }
    }

    private static void verifyDeleteFirstRejected(Fixture f, UUID student) throws Exception {
        QaSeed deleteFirst = f.seed(student, "先删除后拒绝", "不会被绑定", 1, "COMPLETED");
        try (Connection holder = f.source.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT id FROM public.qa_session WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, deleteFirst.session());
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
            }
            ExecutorService submitPool = Executors.newSingleThreadExecutor();
            try {
                Future<Object> pending = submitPool.submit(() -> {
                    try {
                        return f.submissions().submit(student, AccessLevel.STUDENT, "delete-first",
                                new FeedbackCommands.SubmitFeedback("answer", deleteFirst.answer(),
                                        "answer_error", "迟到", null, null, List.of()));
                    } catch (Throwable failure) {
                        return failure;
                    }
                });
                f.awaitBlockedLockedQuery("%qa_session%");
                try (PreparedStatement update = holder.prepareStatement(
                        "UPDATE public.qa_session SET deleted_at = clock_timestamp() WHERE id = ?")) {
                    update.setObject(1, deleteFirst.session());
                    update.executeUpdate();
                }
                holder.commit();
                Object result = pending.get(15, TimeUnit.SECONDS);
                assertThat(result).isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("FB-4412");
                });
            } finally {
                submitPool.shutdownNow();
            }
        }
        assertThat(f.count("SELECT count(*) FROM public.feedback WHERE qa_answer_version_id = ?",
                deleteFirst.answer())).isZero();
        assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence WHERE answer_version_id = ?",
                deleteFirst.answer())).isZero();
    }

    private static void verifyArchiveRejectsNewFeedback(Fixture f, UUID student, UUID admin) {
        String archivedAnswer = "归档前正文\n[cite:1]";
        QaSeed archive = f.seed(student, "归档问题", archivedAnswer, 1, "COMPLETED");
        var archiveReceipt = f.submissions().submit(student, AccessLevel.STUDENT, "archive-key",
                new FeedbackCommands.SubmitFeedback("answer", archive.answer(), "answer_error",
                        "答案错误", null, null, List.of()));
        f.handling().assign(admin, AccessLevel.ADMIN, archiveReceipt.feedbackId(),
                new FeedbackCommands.Assignment("take_over", "接手", archiveReceipt.revision(), null));
        f.jdbc.update("UPDATE public.qa_session SET archived_at = clock_timestamp(), "
                + "archive_reason = 'DEPENDENCY_EXPIRED' WHERE id = ?", archive.session());
        var archivedDetail = (FeedbackViews.HandlerFeedbackDetail) f.queries().detail(admin,
                AccessLevel.ADMIN, archiveReceipt.feedbackId());
        var archived = archivedDetail.evidence().stream()
                .filter(FeedbackViews.AnswerEvidence.class::isInstance)
                .map(FeedbackViews.AnswerEvidence.class::cast).findFirst().orElseThrow();
        assertThat(archived.versionId()).isEqualTo(archive.answer());
        assertThat(archived.targetId()).isEqualTo(archive.answer());
        var archivedProjection = f.qaPort().readFeedbackEvidence(archiveReceipt.feedbackId(), admin);
        assertThat(archivedProjection.questionText()).isEqualTo("归档问题");
        assertThat(archivedProjection.content()).isEqualTo(archivedAnswer);
        int archiveFeedbackBefore = f.count("SELECT count(*) FROM public.feedback");
        int archiveEvidenceBefore = f.count("SELECT count(*) FROM public.qa_feedback_evidence");
        assertThatThrownBy(() -> f.submissions().submit(student, AccessLevel.STUDENT,
                "after-archive", new FeedbackCommands.SubmitFeedback("citation",
                        archive.citations().get(0).citationId(), "citation_issue", "归档后",
                        null, null, List.of())))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED");
                });
        assertThat(f.count("SELECT count(*) FROM public.feedback")).isEqualTo(archiveFeedbackBefore);
        assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence"))
                .isEqualTo(archiveEvidenceBefore);
    }

    private static void verifyFailedNotificationRollsBack(Fixture f, UUID student, UUID admin) {
        QaSeed rollback = f.seed(student, "通知失败回滚", "回滚回答", 1, "COMPLETED");
        var rollbackReceipt = f.submissions().submit(student, AccessLevel.STUDENT, "rollback-key",
                new FeedbackCommands.SubmitFeedback("answer", rollback.answer(), "answer_error",
                        "答案错误", null, null, List.of()));
        var rollbackTakeover = f.handling().assign(admin, AccessLevel.ADMIN,
                rollbackReceipt.feedbackId(), new FeedbackCommands.Assignment("take_over", "接手",
                        rollbackReceipt.revision(), null));
        var rollbackAccepted = f.handling().accept(admin, AccessLevel.ADMIN,
                rollbackReceipt.feedbackId(), rollbackTakeover.revision());
        long revisionBefore = f.revision(rollbackReceipt.feedbackId());
        int eventsBefore = f.count("SELECT count(*) FROM public.feedback_event WHERE feedback_id = ?",
                rollbackReceipt.feedbackId());
        int outboxBefore = f.count("SELECT count(*) FROM public.notification_outbox");
        int asyncBefore = f.count("SELECT count(*) FROM public.async_outbox");
        f.jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED' WHERE singleton = true");
        assertThatThrownBy(() -> f.handling().conclude(admin, AccessLevel.ADMIN,
                rollbackReceipt.feedbackId(), new FeedbackCommands.Conclusion("结论", "依据", false,
                        rollbackAccepted.revision())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(f.jdbc.queryForObject("SELECT feedback_stage FROM public.feedback WHERE feedback_id = ?",
                String.class, rollbackReceipt.feedbackId())).isEqualTo("IN_PROGRESS");
        assertThat(f.revision(rollbackReceipt.feedbackId())).isEqualTo(revisionBefore);
        assertThat(f.jdbc.queryForObject("SELECT conclusion_result FROM public.feedback WHERE feedback_id = ?",
                String.class, rollbackReceipt.feedbackId())).isNull();
        assertThat(f.count("SELECT count(*) FROM public.feedback_event WHERE feedback_id = ?",
                rollbackReceipt.feedbackId())).isEqualTo(eventsBefore);
        assertThat(f.count("SELECT count(*) FROM public.notification_outbox")).isEqualTo(outboxBefore);
        assertThat(f.count("SELECT count(*) FROM public.async_outbox")).isEqualTo(asyncBefore);
        f.jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN' WHERE singleton = true");
        f.handling().conclude(admin, AccessLevel.ADMIN, rollbackReceipt.feedbackId(),
                new FeedbackCommands.Conclusion("结论", "依据", false, rollbackAccepted.revision()));
        assertThat(f.jdbc.queryForObject("SELECT feedback_stage FROM public.feedback WHERE feedback_id = ?",
                String.class, rollbackReceipt.feedbackId())).isEqualTo("REPLIED");
        assertThat(f.count("SELECT count(*) FROM public.notification_outbox WHERE subject_id = ? "
                + "AND event_type = ?", rollbackReceipt.feedbackId(),
                NotificationEvents.FEEDBACK_REPLIED)).isOne();
    }

    @Test
    void serializesConcurrentSubmissionAndCompetingHandlers() throws Exception {
        Fixture f = fixture;
        UUID student = UUID.randomUUID();
        UUID admin1 = UUID.randomUUID();
        UUID admin2 = UUID.randomUUID();
        f.admins.active.addAll(List.of(admin1, admin2));
        f.eligibility.eligible.addAll(List.of(admin1, admin2));
        f.actors.put(student, "学生", "student");
        f.actors.put(admin1, "管理员一", "admin");
        f.actors.put(admin2, "管理员二", "admin");

        verifyConcurrentDuplicateSubmission(f, student);
        verifyCompetingHandlers(f, student, admin1, admin2);
    }

    private static void verifyConcurrentDuplicateSubmission(Fixture f, UUID student) throws Exception {
        QaSeed seed = f.seed(student, "并发重复问题", "并发回答", 1, "COMPLETED");
        var request = new FeedbackCommands.SubmitFeedback("answer", seed.answer(), "answer_error",
                "答案错误", null, null, List.of());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> left = pool.submit(() -> {
                start.await();
                try {
                    return f.submissions().submit(student, AccessLevel.STUDENT, "race-a", request);
                } catch (Throwable failure) {
                    return failure;
                }
            });
            Future<Object> right = pool.submit(() -> {
                start.await();
                try {
                    return f.submissions().submit(student, AccessLevel.STUDENT, "race-b", request);
                } catch (Throwable failure) {
                    return failure;
                }
            });
            start.countDown();
            Object leftResult = left.get(15, TimeUnit.SECONDS);
            Object rightResult = right.get(15, TimeUnit.SECONDS);
            List<Object> results = List.of(leftResult, rightResult);
            var winner = results.stream().filter(FeedbackViews.FeedbackSubmitResult.class::isInstance)
                    .map(FeedbackViews.FeedbackSubmitResult.class::cast).findFirst().orElseThrow();
            var loser = results.stream().filter(FeedbackFailure.class::isInstance)
                    .map(FeedbackFailure.class::cast).findFirst().orElseThrow();
            assertThat(loser.status()).isEqualTo(409);
            assertThat(loser.code()).isEqualTo("FB-4409");
            assertThat(loser.details().get("existingFeedbackId")).isEqualTo(winner.feedbackId());
            assertThat(f.count("SELECT count(*) FROM public.feedback WHERE qa_answer_version_id = ?",
                    seed.answer())).isOne();
            assertThat(f.count("SELECT count(*) FROM public.qa_feedback_evidence WHERE answer_version_id = ?",
                    seed.answer())).isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void verifyCompetingHandlers(Fixture f, UUID student, UUID admin1,
            UUID admin2) throws Exception {
        QaSeed competition = f.seed(student, "处理人竞争", "竞争回答", 1, "COMPLETED");
        var receipt = f.submissions().submit(student, AccessLevel.STUDENT, "competition-key",
                new FeedbackCommands.SubmitFeedback("answer", competition.answer(), "answer_error",
                        "答案错误", null, null, List.of()));
        CountDownLatch handlersStart = new CountDownLatch(1);
        ExecutorService handlers = Executors.newFixedThreadPool(2);
        try {
            Future<Object> first = handlers.submit(() -> {
                handlersStart.await();
                try {
                    return f.handling().assign(admin1, AccessLevel.ADMIN, receipt.feedbackId(),
                            new FeedbackCommands.Assignment("take_over", "管理员一接手",
                                    receipt.revision(), null));
                } catch (Throwable failure) {
                    return failure;
                }
            });
            Future<Object> second = handlers.submit(() -> {
                handlersStart.await();
                try {
                    return f.handling().assign(admin2, AccessLevel.ADMIN, receipt.feedbackId(),
                            new FeedbackCommands.Assignment("take_over", "管理员二接手",
                                    receipt.revision(), null));
                } catch (Throwable failure) {
                    return failure;
                }
            });
            handlersStart.countDown();
            Object firstResult = first.get(15, TimeUnit.SECONDS);
            Object secondResult = second.get(15, TimeUnit.SECONDS);
            List<Object> results = List.of(firstResult, secondResult);
            var winner = results.stream().filter(FeedbackViews.FeedbackAssignmentResult.class::isInstance)
                    .map(FeedbackViews.FeedbackAssignmentResult.class::cast).findFirst().orElseThrow();
            var loser = results.stream().filter(FeedbackFailure.class::isInstance)
                    .map(FeedbackFailure.class::cast).findFirst().orElseThrow();
            assertThat(loser.status()).isEqualTo(409);
            assertThat(loser.code()).isEqualTo("FB-4413");
            UUID winnerAdmin = winner.assignee().id();
            UUID loserAdmin = winnerAdmin.equals(admin1) ? admin2 : admin1;
            assertThat(f.jdbc.queryForObject("SELECT assignee_id FROM public.feedback WHERE feedback_id = ?",
                    UUID.class, receipt.feedbackId())).isEqualTo(winnerAdmin);
            assertThat(f.count("SELECT count(*) FROM public.notification_outbox WHERE subject_id = ? "
                    + "AND event_type = ?", receipt.feedbackId(), NotificationEvents.FEEDBACK_ASSIGNED))
                    .isOne();
            UUID assignedIntent = f.outbox(receipt.feedbackId(),
                    "assignment:" + f.revision(receipt.feedbackId()));
            assertThat(f.recipients(assignedIntent)).containsExactly(winnerAdmin);
            assertThat(f.authorizer().canReadEvidence(receipt.feedbackId(), winnerAdmin)).isTrue();
            assertThat(f.authorizer().canReadEvidence(receipt.feedbackId(), loserAdmin)).isFalse();
            assertThat(f.bridge().readFeedbackEvidence(receipt.feedbackId(), winnerAdmin).parts())
                    .isNotEmpty();
            assertThatThrownBy(() -> f.bridge().readFeedbackEvidence(receipt.feedbackId(), loserAdmin))
                    .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                        assertThat(failure.status()).isEqualTo(403);
                        assertThat(failure.code()).isEqualTo("FB-4403");
                    });
        } finally {
            handlers.shutdownNow();
        }
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

}
