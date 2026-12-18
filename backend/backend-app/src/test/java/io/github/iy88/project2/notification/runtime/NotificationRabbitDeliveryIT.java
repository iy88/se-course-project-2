package io.github.iy88.project2.notification.runtime;

import static io.github.iy88.project2.notification.runtime.NotificationDatabaseFixture.withIsolatedDatabase;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.CourseAuthoringService;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.CourseSupport;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.feedback.FeedbackCommands;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.feedback.FeedbackSubmissions;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationFailure;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationQueryService;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.notification.NotificationRoutes;
import io.github.iy88.project2.notification.NotificationViews;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.support.PersistenceAnnotationBeanPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL LISTEN/NOTIFY + RabbitMQ delivery for notification.inbox without scheduled scans. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class NotificationRabbitDeliveryIT {

    @Test
    void committedRegistrationEntersInboxWhileRollbackAndDuplicateDeliveryAreIdempotent() throws Exception {
        withIsolatedDatabase("notification_outbox_it_", NotificationRabbitDeliveryIT::runScenario);
    }

    @Test
    void courseReviewRejectionsAndMaintenanceActionsPersistExactNotifications() throws Exception {
        var accounts = new NotificationAccountFixture();
        var people = new CoursePeople(accounts.teacher("教师甲"), accounts.teacher("教师乙"),
                accounts.teacher("教师丙"), accounts.administrator("管理员甲"),
                accounts.administrator("管理员乙"));
        withIsolatedDatabase("notification_course_it_", (source, epoch) ->
                withMessaging(source, accounts, new NotificationEvidenceFixture(), session ->
                        runCourseLifecycle(session, epoch, people)));
    }

    @Test
    void feedbackSubmissionAndHandlingPersistExactNotifications() throws Exception {
        var accounts = new NotificationAccountFixture();
        var people = new FeedbackPeople(accounts.student("提交学生"), accounts.teacher("维护教师"),
                accounts.administrator("管理员甲"), accounts.administrator("管理员乙"));
        var evidence = new NotificationEvidenceFixture();
        withIsolatedDatabase("notification_feedback_it_", (source, epoch) ->
                withMessaging(source, accounts, evidence, session ->
                        runFeedbackLifecycle(session, epoch, evidence, people)));
    }

    private record CoursePeople(UUID teacherA, UUID teacherB, UUID teacherC, UUID adminA, UUID adminB) { }

    private record FeedbackPeople(UUID submitter, UUID maintainer, UUID adminA, UUID adminB) { }

    private record FeedbackSubmissionTargets(UUID normal, UUID fallback, UUID course, UUID content) { }

    private record ExpectedNotification(String subjectType, UUID subjectId, String eventKey, String eventType,
            UUID transferId, Set<UUID> recipients, String summary) { }

    private static void runCourseLifecycle(MessagingSession session, UUID epoch, CoursePeople people)
            throws Exception {
        var jdbc = session.jdbc();
        var authoring = session.context().getBean(CourseAuthoringService.class);
        var reviews = session.context().getBean(CourseReviewService.class);
        var maintenance = session.context().getBean(CourseMaintenanceService.class);
        var sharedReview = submittedReview(authoring, reviews, actor(people.teacherA(), false), "共享池课程");
        assertReviewSubmitted(session, epoch, sharedReview.requestId(), people);
        authoring.changeMaintainers(actor(people.adminA(), true), sharedReview.courseId(),
                new CourseAuthoringService.MaintainerRequest(List.of(people.teacherB()), List.of()));
        var rejected = reviews.decide(actor(people.adminA(), true), sharedReview.requestId(),
                rejectModification("补充共享资料"));
        UUID itemId = rejected.maintenanceItemId();
        assertThat(itemId).isNotNull();
        assertThat(jdbc.queryForObject(
                "SELECT disposition FROM public.course_maintenance_item WHERE id = ?", String.class, itemId))
                .isEqualTo("SHARED_POOL");
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:1",
                NotificationEvents.COURSE_POOL_AVAILABLE, null,
                Set.of(people.teacherA(), people.teacherB(), people.adminA(), people.adminB()),
                "有课程维护事项等待接手"));
        verifyMaintenanceLifecycle(session, epoch, maintenance, itemId, people);
        verifyAdministratorFallbackReview(session, epoch, authoring, reviews, maintenance, people);
        assertThat(count(jdbc, "SELECT count(*) FROM public.notification_outbox")).isEqualTo(12);
        assertThat(count(jdbc, "SELECT count(*) FROM public.notification")).isEqualTo(30);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.async_outbox WHERE publish_state = 'CONFIRMED'
                """)).isEqualTo(12);
    }

    private static void assertReviewSubmitted(MessagingSession session, UUID epoch, UUID requestId,
            CoursePeople people) throws Exception {
        assertDelivered(session.jdbc(), session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_REVIEW_REQUEST, requestId, "submitted",
                NotificationEvents.COURSE_REVIEW_SUBMITTED, null, Set.of(people.adminA(), people.adminB()),
                "有新的课程审核申请等待审核"));
    }

    private static void assertItemChange(MessagingSession session, UUID epoch, UUID itemId, int sequence,
            String event, Set<UUID> recipients, String summary) throws Exception {
        assertDelivered(session.jdbc(), session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:" + sequence, event,
                null, recipients, summary));
    }

    private static void verifyMaintenanceLifecycle(MessagingSession session, UUID epoch,
            CourseMaintenanceService maintenance, UUID itemId, CoursePeople people) throws Exception {
        var jdbc = session.jdbc();
        var actorA = actor(people.teacherA(), false);
        var actorB = actor(people.teacherB(), false);
        var claimed = maintenance.act(actorA, itemId, action("CLAIM", 1, null, null, null, null));
        assertThat(claimed.revision()).isEqualTo(2);
        assertThat(claimed.assignee().accountId()).isEqualTo(people.teacherA());
        assertItemChange(session, epoch, itemId, 2, NotificationEvents.COURSE_CLAIMED,
                Set.of(people.adminA(), people.adminB(), people.teacherA()), "有课程维护事项已被接手");
        var firstRequest = action("REQUEST_TRANSFER", 2, people.teacherB(), null, null, null);
        var firstTransfer = maintenance.act(actorA, itemId, "request-first-transfer", firstRequest);
        UUID firstTransferId = firstTransfer.pendingTransfer().transferId();
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:3",
                NotificationEvents.COURSE_TRANSFER_REQUESTED, firstTransferId, Set.of(people.teacherB()),
                "收到课程维护事项移交请求"));
        maintenance.act(actorA, itemId, action("WITHDRAW_TRANSFER", 3, null, firstTransferId, null, null));
        var transferParticipants = Set.of(people.adminA(), people.adminB(), people.teacherA(), people.teacherB());
        assertItemChange(session, epoch, itemId, 4, NotificationEvents.COURSE_TRANSFER_RESOLVED,
                transferParticipants, "课程维护事项移交已有结果");
        var secondTransfer = maintenance.act(actorA, itemId,
                action("REQUEST_TRANSFER", 4, people.teacherB(), null, null, null));
        UUID secondTransferId = secondTransfer.pendingTransfer().transferId();
        assertThat(secondTransferId).isNotEqualTo(firstTransferId);
        var replay = maintenance.act(actorA, itemId, "request-first-transfer", firstRequest);
        assertThat(replay.revision()).isEqualTo(secondTransfer.revision());
        assertThat(replay.pendingTransfer().transferId()).isEqualTo(secondTransferId);
        var invitations = maintenance.list(actorB, "OPEN", "ASSIGNED", 1, 20);
        assertThat(invitations.total()).isEqualTo(1);
        assertThat(invitations.items()).extracting(CourseViews.MaintenanceItem::itemId).containsExactly(itemId);
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:5",
                NotificationEvents.COURSE_TRANSFER_REQUESTED, secondTransferId, Set.of(people.teacherB()),
                "收到课程维护事项移交请求"));
        assertThatThrownBy(() -> maintenance.act(actorB, itemId,
                action("ACCEPT_TRANSFER", 5, null, firstTransferId, null, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("TRANSFER_NOT_PENDING"));
        var unchanged = maintenance.get(actor(people.adminA(), true), itemId);
        assertThat(unchanged.revision()).isEqualTo(5);
        assertThat(unchanged.assignee().accountId()).isEqualTo(people.teacherA());
        assertThat(unchanged.pendingTransfer().transferId()).isEqualTo(secondTransferId);
        maintenance.act(actorB, itemId, action("ACCEPT_TRANSFER", 5, null, secondTransferId, null, null));
        assertItemChange(session, epoch, itemId, 6, NotificationEvents.COURSE_TRANSFER_RESOLVED,
                transferParticipants, "课程维护事项移交已有结果");
        maintenance.act(actorB, itemId, action("UPDATE_PROGRESS", 6, null, null, "已按审核意见修改", null));
        var responsibility = Set.of(people.adminA(), people.adminB(), people.teacherB());
        assertItemChange(session, epoch, itemId, 7, NotificationEvents.COURSE_PROGRESS_UPDATED,
                responsibility, "课程维护事项进展已更新");
        var completed = maintenance.act(actorB, itemId,
                action("COMPLETE", 7, null, null, null, "修改完成"));
        assertThat(completed.status()).isEqualTo("CLOSED");
        assertThat(completed.conclusion()).isEqualTo("修改完成");
        assertThat(completed.closedAt()).isNotNull();
        assertItemChange(session, epoch, itemId, 8, NotificationEvents.COURSE_COMPLETED,
                responsibility, "课程维护事项已办结");
        var closed = maintenance.list(actorA, "CLOSED", null, 1, 20);
        assertThat(closed.total()).isEqualTo(1);
        assertThat(closed.items()).extracting(CourseViews.MaintenanceItem::itemId).containsExactly(itemId);
        assertThat(jdbc.queryForList("""
                SELECT action FROM public.course_maintenance_event WHERE item_id = ? ORDER BY seq
                """, String.class, itemId)).containsExactly("CREATED", "CLAIMED", "TRANSFER_REQUESTED",
                "TRANSFER_WITHDRAWN", "TRANSFER_REQUESTED", "TRANSFER_ACCEPTED", "PROGRESS_UPDATED",
                "COMPLETED");
        assertThat(jdbc.queryForObject("""
                SELECT progress FROM public.course_maintenance_event WHERE item_id = ? AND seq = 7
                """, String.class, itemId)).isEqualTo("已按审核意见修改");
        assertThat(jdbc.queryForObject("""
                SELECT conclusion FROM public.course_maintenance_event WHERE item_id = ? AND seq = 8
                """, String.class, itemId)).isEqualTo("修改完成");
        assertThat(jdbc.queryForList("""
                SELECT status FROM public.course_maintenance_transfer WHERE item_id = ?
                """, String.class, itemId)).containsExactlyInAnyOrder("WITHDRAWN", "ACCEPTED");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM public.course_maintenance_item WHERE id = ?
                """, String.class, itemId)).isEqualTo("CLOSED");
    }

    private static void verifyAdministratorFallbackReview(MessagingSession session, UUID epoch,
            CourseAuthoringService authoring, CourseReviewService reviews, CourseMaintenanceService maintenance,
            CoursePeople people) throws Exception {
        var jdbc = session.jdbc();
        var fallbackReview = submittedReview(authoring, reviews, actor(people.teacherA(), false), "兜底课程");
        assertReviewSubmitted(session, epoch, fallbackReview.requestId(), people);
        authoring.changeMaintainers(actor(people.adminA(), true), fallbackReview.courseId(),
                new CourseAuthoringService.MaintainerRequest(List.of(), List.of(people.teacherA())));
        verifyReviewRollback(session, reviews, fallbackReview.requestId(), people.adminA());
        var rejected = reviews.decide(actor(people.adminA(), true), fallbackReview.requestId(),
                rejectModification("补充兜底材料"));
        UUID itemId = rejected.maintenanceItemId();
        assertThat(itemId).isNotNull();
        assertThat(jdbc.queryForObject(
                "SELECT disposition FROM public.course_maintenance_item WHERE id = ?", String.class, itemId))
                .isEqualTo("ADMIN_PENDING");
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:1",
                NotificationEvents.COURSE_ADMIN_FALLBACK, null, Set.of(people.adminA(), people.adminB()),
                "有课程维护事项等待管理员处理"));
        var assigned = maintenance.act(actor(people.adminA(), true), itemId,
                action("ASSIGN_FALLBACK", 1, people.teacherC(), null, null, null));
        assertThat(assigned.revision()).isEqualTo(2);
        assertThat(assigned.assignee().accountId()).isEqualTo(people.teacherC());
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, itemId, "history:2",
                NotificationEvents.COURSE_ASSIGNED, null, Set.of(people.teacherC()),
                "有课程维护事项已指派给你"));
        assertThat(jdbc.queryForList("""
                SELECT action FROM public.course_maintenance_event WHERE item_id = ? ORDER BY seq
                """, String.class, itemId)).containsExactly("CREATED", "ADMIN_ASSIGNED");
    }

    private static void verifyReviewRollback(MessagingSession session, CourseReviewService reviews,
            UUID requestId, UUID administratorId) throws Exception {
        var jdbc = session.jdbc();
        long intents = count(jdbc, "SELECT count(*) FROM public.notification_outbox");
        var transactions = new TransactionTemplate(session.context().getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> {
            var decision = reviews.decide(actor(administratorId, true), requestId,
                    rejectModification("已回滚的修改要求"));
            assertThat(decision.maintenanceItemId()).isNotNull();
            status.setRollbackOnly();
        });
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.course_maintenance_item WHERE source_review_request_id = ?
                """, requestId)).isZero();
        assertThat(count(jdbc, "SELECT count(*) FROM public.notification_outbox")).isEqualTo(intents);
        assertThat(awaitEnvelopes(session.channel(), session.probe(), Duration.ofMillis(400))).isEmpty();
    }

    private static void runFeedbackLifecycle(MessagingSession session, UUID epoch,
            NotificationEvidenceFixture evidence, FeedbackPeople people) throws Exception {
        var jdbc = session.jdbc();
        var submissions = session.context().getBean(FeedbackSubmissions.class);
        var handling = session.context().getBean(FeedbackHandling.class);
        UUID normalTarget = UUID.randomUUID();
        UUID fallbackTarget = UUID.randomUUID();
        var targets = new FeedbackSubmissionTargets(normalTarget, fallbackTarget,
                UUID.randomUUID(), UUID.randomUUID());
        evidence.target(normalTarget, "正常反馈目标", List.of(people.maintainer()));
        evidence.target(fallbackTarget, "资料内容证据", List.of());
        UUID feedbackId = submitFeedbackWithFallback(session, epoch, submissions, people, targets);
        verifyFeedbackAssignmentsAndConclusion(session, epoch, handling, evidence, people, feedbackId,
                fallbackTarget);
        verifyFeedbackDisputeAndReviewConclusion(session, epoch, handling, people, feedbackId);
        assertThat(jdbc.queryForList("""
                SELECT event_type FROM public.feedback_event WHERE feedback_id = ? ORDER BY event_revision
                """, String.class, feedbackId)).containsExactly("SUBMITTED", "ASSIGNED", "ACCEPTED",
                "TRANSFER_REQUESTED", "ASSIGNED", "CONCLUDED", "DISPUTED", "ASSIGNED", "CONCLUDED");
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.notification_outbox
                WHERE subject_type = 'FEEDBACK' AND subject_id = ?
                """, feedbackId)).isEqualTo(8);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.notification
                WHERE outbox_id IN (SELECT id FROM public.notification_outbox
                    WHERE subject_type = 'FEEDBACK' AND subject_id = ?)
                """, feedbackId)).isEqualTo(11);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.notification
                WHERE recipient_id = ? AND summary = '你的反馈已回复'
                """, people.submitter())).isEqualTo(2);
    }

    private static UUID submitFeedbackWithFallback(MessagingSession session, UUID epoch,
            FeedbackSubmissions submissions, FeedbackPeople people, FeedbackSubmissionTargets targets)
            throws Exception {
        var jdbc = session.jdbc();
        var normal = submissions.submit(people.submitter(), AccessLevel.STUDENT, "feedback-normal",
                new FeedbackCommands.SubmitFeedback("material", targets.normal(), "material_content",
                        "正常提交只分派不额外提醒", targets.course(), targets.content(), List.of()));
        assertThat(normal.assignee().id()).isEqualTo(people.maintainer());
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.notification_outbox
                WHERE subject_type = 'FEEDBACK' AND subject_id = ?
                """, normal.feedbackId())).isZero();
        var fallback = submissions.submit(people.submitter(), AccessLevel.STUDENT, "feedback-fallback",
                new FeedbackCommands.SubmitFeedback("material", targets.fallback(), "material_content",
                        "资料内容与课程不一致", targets.course(), targets.content(), List.of()));
        assertThat(fallback.assignee()).isNull();
        assertThat(fallback.transferReason()).isEqualTo("NO_ELIGIBLE_MAINTAINER");
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, fallback.feedbackId(), "created",
                NotificationEvents.FEEDBACK_ADMIN_FALLBACK, null, Set.of(people.adminA(), people.adminB()),
                "有一条资料内容反馈交由管理员处理"));
        return fallback.feedbackId();
    }

    private static void verifyFeedbackAssignmentsAndConclusion(MessagingSession session, UUID epoch,
            FeedbackHandling handling, NotificationEvidenceFixture evidence, FeedbackPeople people,
            UUID feedbackId, UUID fallbackTarget) throws Exception {
        var jdbc = session.jdbc();
        var takeover = handling.assign(people.adminA(), AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("take_over", "管理员接手兜底", 1L, null));
        assertThat(takeover.revision()).isEqualTo(2);
        assertThat(takeover.assignee().id()).isEqualTo(people.adminA());
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "assignment:2",
                NotificationEvents.FEEDBACK_ASSIGNED, null, Set.of(people.adminA()),
                "有一条反馈已分派给你处理"));
        var accepted = handling.accept(people.adminA(), AccessLevel.ADMIN, feedbackId, 2L);
        assertThat(accepted.revision()).isEqualTo(3);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.notification_outbox
                WHERE subject_type = 'FEEDBACK' AND subject_id = ?
                """, feedbackId)).isEqualTo(2);
        var transfer = handling.assign(people.adminA(), AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("request_transfer", "请复核结论", 3L, null));
        assertThat(transfer.revision()).isEqualTo(4);
        assertThat(transfer.pendingTransferRequest()).isNotNull();
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "assignment:4",
                NotificationEvents.FEEDBACK_TRANSFER_REQUESTED, null,
                Set.of(people.adminA(), people.adminB()), "收到反馈移交申请"));
        evidence.maintainers(fallbackTarget, List.of(people.maintainer()));
        var reassigned = handling.assign(people.adminA(), AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("reassign", "改派资料维护人", 4L, people.maintainer()));
        assertThat(reassigned.revision()).isEqualTo(5);
        assertThat(reassigned.assignee().id()).isEqualTo(people.maintainer());
        assertThat(reassigned.pendingTransferRequest()).isNull();
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "assignment:5",
                NotificationEvents.FEEDBACK_ASSIGNED, null, Set.of(people.maintainer()),
                "有一条反馈已分派给你处理"));
        var concluded = handling.conclude(people.maintainer(), AccessLevel.TEACHER, feedbackId,
                new FeedbackCommands.Conclusion("已修正资料", "新版本已发布", true, 5L));
        assertThat(concluded.stage()).isEqualTo("replied");
        assertThat(concluded.handler().id()).isEqualTo(people.maintainer());
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "conclusion:6",
                NotificationEvents.FEEDBACK_REPLIED, null, Set.of(people.submitter()),
                "你的反馈已回复"));
    }

    private static void verifyFeedbackDisputeAndReviewConclusion(MessagingSession session, UUID epoch,
            FeedbackHandling handling, FeedbackPeople people, UUID feedbackId) throws Exception {
        var jdbc = session.jdbc();
        var disputed = handling.dispute(people.submitter(), AccessLevel.STUDENT, feedbackId,
                new FeedbackCommands.Dispute("新版本仍有不一致"));
        assertThat(disputed.disputeCount()).isEqualTo(1);
        assertThat(disputed.assignee()).isNull();
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "dispute:7",
                NotificationEvents.FEEDBACK_DISPUTED, null, Set.of(people.adminA(), people.adminB()),
                "有反馈异议等待管理员处理"));
        var reviewTakeover = handling.assign(people.adminA(), AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("take_over", "管理员复核异议", 7L, null));
        assertThat(reviewTakeover.revision()).isEqualTo(8);
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "assignment:8",
                NotificationEvents.FEEDBACK_ASSIGNED, null, Set.of(people.adminA()),
                "有一条反馈已分派给你处理"));
        var reviewConcluded = handling.conclude(people.adminA(), AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Conclusion("维持原结论", "复核资料版本确认一致", false, 8L));
        assertThat(reviewConcluded.stage()).isEqualTo("replied");
        assertThat(reviewConcluded.handler().id()).isEqualTo(people.adminA());
        assertDelivered(jdbc, session.channel(), session.probe(), epoch, new ExpectedNotification(
                NotificationEvents.FEEDBACK, feedbackId, "conclusion:9",
                NotificationEvents.FEEDBACK_REPLIED, null, Set.of(people.submitter()),
                "你的反馈已回复"));
        assertThat(jdbc.queryForObject("""
                SELECT feedback_stage FROM public.feedback WHERE feedback_id = ?
                """, String.class, feedbackId)).isEqualTo("REPLIED");
        assertThat(jdbc.queryForObject("""
                SELECT feedback_revision FROM public.feedback WHERE feedback_id = ?
                """, Long.class, feedbackId)).isEqualTo(9L);
        assertThat(jdbc.queryForObject("""
                SELECT conclusion_result FROM public.feedback WHERE feedback_id = ?
                """, String.class, feedbackId)).isEqualTo("维持原结论");
    }

    private static CourseViews.ReviewRequestView submittedReview(CourseAuthoringService authoring,
            CourseReviewService reviews, CourseSupport.Actor teacher, String name) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest(name, "课程介绍"));
        authoring.saveStructure(teacher, created.courseId(), new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        return reviews.submit(teacher, created.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核"));
    }

    private static CourseReviewService.Decision rejectModification(String requirement) {
        return new CourseReviewService.Decision("REJECT", null, "需要修改", true, requirement);
    }

    private static CourseSupport.Actor actor(UUID accountId, boolean admin) {
        return new CourseSupport.Actor(accountId, admin ? "ADMIN" : "TEACHER", admin);
    }

    private static CourseMaintenanceService.ActionInput action(String action, long revision, UUID target,
            UUID transferId, String progress, String conclusion) {
        return new CourseMaintenanceService.ActionInput(action, revision, target, transferId, progress,
                conclusion);
    }

    private static UUID assertDelivered(JdbcTemplate jdbc, Channel channel, String probe, UUID epoch,
            ExpectedNotification expected) throws Exception {
        UUID intentId = intentId(jdbc, expected.subjectType(), expected.subjectId(), expected.eventKey());
        List<UUID> recipients = expected.recipients().stream().sorted().toList();
        await("delivery of " + expected.eventKey(), Duration.ofSeconds(10), () ->
                "SENT".equals(outboxRow(jdbc, intentId).deliveryState())
                        && count(jdbc, "SELECT count(*) FROM public.notification WHERE outbox_id = ?", intentId)
                                == recipients.size()
                        && count(jdbc, """
                                SELECT count(*) FROM public.event_consumer_receipt
                                WHERE event_or_task_id = ? AND receipt_state = 'COMPLETED'
                                """, intentId) == 1
                        && count(jdbc, """
                                SELECT count(*) FROM public.async_outbox
                                WHERE event_or_task_id = ? AND publish_state = 'CONFIRMED'
                                """, intentId) == 1);
        OutboxRow row = outboxRow(jdbc, intentId);
        assertThat(row.subjectType()).isEqualTo(expected.subjectType());
        assertThat(row.subjectId()).isEqualTo(expected.subjectId());
        assertThat(row.eventKey()).isEqualTo(expected.eventKey());
        assertThat(row.eventType()).isEqualTo(expected.eventType());
        assertThat(row.transferId()).isEqualTo(expected.transferId());
        assertThat(row.recipients()).containsExactlyElementsOf(recipients);
        assertThat(row.deliveryState()).isEqualTo("SENT");
        assertThat(row.dispatchNo()).isEqualTo(1);
        assertThat(row.attemptCount()).isZero();
        assertThat(row.deliveredAt()).isNotNull();
        assertThat(row.lastErrorCode()).isNull();
        List<NotificationRow> notifications = notificationRows(jdbc).stream()
                .filter(notification -> notification.outboxId().equals(intentId)).toList();
        assertThat(notifications).extracting(NotificationRow::recipientId)
                .containsExactlyInAnyOrderElementsOf(recipients);
        assertThat(notifications).extracting(NotificationRow::summary).containsOnly(expected.summary());
        assertThat(notifications).allMatch(notification -> notification.readAt() == null);
        assertInboxEnvelope(awaitEnvelope(channel, probe, intentId), intentId, epoch);
        return intentId;
    }

    private static MessageEnvelope awaitEnvelope(Channel channel, String probe, UUID intentId)
            throws Exception {
        List<MessageEnvelope> delivered = new ArrayList<>();
        await("notification envelope " + intentId, Duration.ofSeconds(5), () -> {
            delivered.addAll(drainEnvelopes(channel, probe));
            return delivered.stream().anyMatch(envelope -> envelope.eventOrTaskId().equals(intentId));
        });
        return delivered.stream().filter(envelope -> envelope.eventOrTaskId().equals(intentId))
                .findFirst().orElseThrow();
    }

    private static void assertInboxEnvelope(MessageEnvelope envelope, UUID intentId, UUID epoch) {
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.producer()).isEqualTo(NotificationRoutes.PRODUCER);
        assertThat(envelope.sourceType()).isEqualTo(NotificationRoutes.SOURCE_TYPE);
        assertThat(envelope.sourceId()).isEqualTo(intentId);
        assertThat(envelope.payloadRef()).isEqualTo(intentId.toString());
        assertThat(envelope.sourceVersion()).isEqualTo(1);
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(envelope.recoveryEpoch()).isEqualTo(epoch);
        assertThat(envelope.destination()).isEqualTo(NotificationRoutes.EXCHANGE);
        assertThat(envelope.routingKey()).isEqualTo(NotificationRoutes.INBOX_ROUTING_KEY);
    }

    private static void runScenario(PGSimpleDataSource source, UUID epoch) throws Exception {
        withMessaging(source, new NotificationAccountFixture(), new NotificationEvidenceFixture(), session -> {
            var context = session.context();
            var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var scenario = new Scenario(session.channel(), session.probe(), session.jdbc(), transactions,
                    context.getBean(NotificationRegistration.class),
                    context.getBean(NotificationInboxService.class),
                    context.getBean(NotificationQueryService.class), session.publishConnection());
            verifyRollback(scenario);
            SourceEvents events = verifyDelivery(scenario, epoch);
            verifyStoredNotifications(scenario.jdbc(), events);
            verifyReadAndReplay(scenario, events);
        });
    }

    private static void withMessaging(PGSimpleDataSource source, NotificationAccountFixture accounts,
            NotificationEvidenceFixture evidence, MessagingScenario scenario) throws Exception {
        int port = Integer.getInteger("it.testRabbitPort");
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setPort(port);
        client.setUsername("guest");
        client.setPassword("guest");
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        try (var connection = client.newConnection(); var channel = connection.createChannel()) {
            channel.exchangeDeclare(NotificationRoutes.EXCHANGE, "direct", true);
            declareQueue(channel, NotificationRoutes.INBOX_QUEUE, NotificationRoutes.INBOX_ROUTING_KEY);
            String probe = channel.queueDeclare().getQueue();
            channel.queueBind(probe, NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY);
            channel.queuePurge(NotificationRoutes.INBOX_QUEUE);
            try (var context = context(source, accounts, evidence)) {
                var jdbc = new JdbcTemplate(source);
                var inbox = context.getBean(NotificationInboxService.class);
                var publishConnection = new CachingConnectionFactory(client);
                publishConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
                publishConnection.setPublisherReturns(true);
                var consumeConnection = new CachingConnectionFactory(client);
                var messaging = new NotificationMessaging(context.getBean(OutboxStore.class),
                        context.getBean(RuntimeStateStore.class), context.getBean(ConsumerReceiptStore.class),
                        context.getBean(TransactionRunner.class), inbox, context.getBean(Clock.class),
                        publishConnection, consumeConnection, Duration.ofSeconds(5),
                        new NotificationMessaging.Limits(20, 1, 1), source);
                try {
                    messaging.start();
                    PostgresNotificationListener listener = listenerOf(messaging);
                    assertThat(listener.awaitReady(Duration.ofSeconds(5)))
                            .as("LISTEN connection did not become ready")
                            .isTrue();
                    scenario.run(new MessagingSession(channel, probe, jdbc, context, publishConnection));
                } finally {
                    messaging.close();
                }
            }
        }
    }

    private record MessagingSession(Channel channel, String probe, JdbcTemplate jdbc,
            AnnotationConfigApplicationContext context, CachingConnectionFactory publishConnection) { }

    @FunctionalInterface
    private interface MessagingScenario {
        void run(MessagingSession session) throws Exception;
    }

    private record Scenario(Channel channel, String probe, JdbcTemplate jdbc,
            TransactionTemplate transactions, NotificationRegistration registration, NotificationInboxService inbox,
            NotificationQueryService queries, CachingConnectionFactory publisher) { }

    private record SourceEvents(NotificationIntent transfer, NotificationIntent feedback, UUID recipientA,
            UUID recipientB, UUID transferIntentId, UUID feedbackIntentId, List<MessageEnvelope> deliveries) { }

    private static void verifyRollback(Scenario scenario) throws Exception {
        Instant occurredAt = Instant.parse("2026-12-04T12:00:00.123456789Z");
        UUID recipientA = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        UUID recipientB = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
        UUID rolledBackSubject = UUID.randomUUID();
        var rolledBack = new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM,
                rolledBackSubject, "history:1", NotificationEvents.COURSE_POOL_AVAILABLE, occurredAt,
                Set.of(recipientA, recipientB), null);
        scenario.transactions().executeWithoutResult(status -> {
            scenario.registration().register(rolledBack);
            status.setRollbackOnly();
        });
        assertThat(awaitEnvelopes(scenario.channel(), scenario.probe(), Duration.ofMillis(1200)))
                .as("rolled-back scenario.registration() was published")
                .isEmpty();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification_outbox")).isZero();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.async_outbox")).isZero();
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification")).isZero();
    }

    private static SourceEvents verifyDelivery(Scenario scenario, UUID epoch) throws Exception {
        Instant occurredAt = Instant.parse("2026-12-04T12:00:00.123456789Z");
        UUID recipientA = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        UUID recipientB = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
        UUID transferId = UUID.randomUUID();
        UUID transferSubject = UUID.randomUUID();
        var transferIntent = new NotificationIntent(NotificationEvents.COURSE_MAINTENANCE_ITEM,
                transferSubject, "history:3", NotificationEvents.COURSE_TRANSFER_REQUESTED, occurredAt,
                Set.of(recipientB, recipientA), transferId);
        UUID feedbackSubject = UUID.randomUUID();
        var feedbackIntent = new NotificationIntent(NotificationEvents.FEEDBACK, feedbackSubject,
                "conclusion:3", NotificationEvents.FEEDBACK_REPLIED, occurredAt.plusSeconds(1),
                Set.of(recipientA), null);
        scenario.transactions().executeWithoutResult(status -> {
            scenario.registration().register(transferIntent);
            scenario.registration().register(feedbackIntent);
        });

        List<MessageEnvelope> delivered = new ArrayList<>();
        await("two committed notification envelopes", Duration.ofSeconds(10), () -> {
            delivered.addAll(drainEnvelopes(scenario.channel(), scenario.probe()));
            return delivered.size() >= 2;
        });
        await("inbox rows, SENT state and completed root receipts", Duration.ofSeconds(10), () ->
                count(scenario.jdbc(), "SELECT count(*) FROM public.notification") == 3
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.notification_outbox
                                WHERE delivery_state = 'SENT'
                                """) == 2
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.event_consumer_receipt
                                WHERE receipt_state = 'COMPLETED'
                                """) == 2
                        && count(scenario.jdbc(), """
                                SELECT count(*) FROM public.async_outbox
                                WHERE publish_state = 'CONFIRMED'
                                """) == 2);
        assertThat(delivered).hasSize(2);

        UUID transferIntentId = intentId(scenario.jdbc(), NotificationEvents.COURSE_MAINTENANCE_ITEM,
                transferSubject, "history:3");
        UUID feedbackIntentId = intentId(scenario.jdbc(), NotificationEvents.FEEDBACK,
                feedbackSubject, "conclusion:3");
        assertThat(delivered).extracting(MessageEnvelope::eventOrTaskId)
                .containsExactlyInAnyOrder(transferIntentId, feedbackIntentId);
        for (MessageEnvelope envelope : delivered) {
            assertInboxEnvelope(envelope, envelope.eventOrTaskId(), epoch);
        }
        return new SourceEvents(transferIntent, feedbackIntent, recipientA, recipientB,
                transferIntentId, feedbackIntentId, List.copyOf(delivered));
    }

    private static void verifyStoredNotifications(JdbcTemplate jdbc, SourceEvents events) {
        OutboxRow transferRow = outboxRow(jdbc, events.transferIntentId());
        List<UUID> sortedRecipients = List.of(events.recipientA(), events.recipientB()).stream().sorted().toList();
        assertThat(transferRow.subjectType()).isEqualTo(NotificationEvents.COURSE_MAINTENANCE_ITEM);
        assertThat(transferRow.subjectId()).isEqualTo(events.transfer().subjectId());
        assertThat(transferRow.eventKey()).isEqualTo("history:3");
        assertThat(transferRow.eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_REQUESTED);
        assertThat(transferRow.occurredAt()).isEqualTo(events.transfer().occurredAt().truncatedTo(ChronoUnit.MICROS));
        assertThat(transferRow.recipients()).containsExactlyElementsOf(sortedRecipients);
        assertThat(transferRow.transferId()).isEqualTo(events.transfer().transferId());
        assertThat(transferRow.deliveryState()).isEqualTo("SENT");
        assertThat(transferRow.dispatchNo()).isEqualTo(1);
        assertThat(transferRow.attemptCount()).isZero();
        assertThat(transferRow.deliveredAt()).isNotNull();
        assertThat(transferRow.lastErrorCode()).isNull();

        OutboxRow feedbackRow = outboxRow(jdbc, events.feedbackIntentId());
        assertThat(feedbackRow.subjectType()).isEqualTo(NotificationEvents.FEEDBACK);
        assertThat(feedbackRow.subjectId()).isEqualTo(events.feedback().subjectId());
        assertThat(feedbackRow.eventKey()).isEqualTo("conclusion:3");
        assertThat(feedbackRow.eventType()).isEqualTo(NotificationEvents.FEEDBACK_REPLIED);
        assertThat(feedbackRow.recipients()).containsExactly(events.recipientA());
        assertThat(feedbackRow.transferId()).isNull();
        assertThat(feedbackRow.deliveryState()).isEqualTo("SENT");
        assertThat(feedbackRow.deliveredAt()).isNotNull();

        List<NotificationRow> notifications = notificationRows(jdbc);
        assertThat(notifications).hasSize(3);
        assertThat(notifications).extracting(NotificationRow::outboxId)
                .containsOnly(events.transferIntentId(), events.transferIntentId(), events.feedbackIntentId());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::recipientId)
                .containsExactlyInAnyOrder(events.recipientA(), events.recipientB());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::summary).containsOnly("收到课程维护事项移交请求");
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.transferIntentId()))
                .extracting(NotificationRow::createdAt).containsOnly(
                        notifications.stream().filter(row -> row.outboxId().equals(events.transferIntentId()))
                                .findFirst().orElseThrow().createdAt());
        assertThat(notifications).filteredOn(row -> row.outboxId().equals(events.feedbackIntentId()))
                .extracting(NotificationRow::summary).containsOnly("你的反馈已回复");
        assertThat(notifications).allMatch(row -> row.readAt() == null);
    }

    private static void verifyReadAndReplay(Scenario scenario, SourceEvents events) throws Exception {
        var queries = scenario.queries();
        var transferIntent = events.transfer();
        UUID recipientA = events.recipientA();
        UUID recipientB = events.recipientB();
        UUID transferId = transferIntent.transferId();
        UUID transferSubject = transferIntent.subjectId();
        UUID feedbackSubject = events.feedback().subjectId();
        UUID transferIntentId = events.transferIntentId();
        List<MessageEnvelope> delivered = events.deliveries();

        NotificationViews.SiteNotificationPage pageA = queries.list(recipientA, false, 1, 20);
        NotificationViews.SiteNotificationPage pageB = queries.list(recipientB, false, 1, 20);
        assertThat(pageA.total()).isEqualTo(2);
        assertThat(pageA.items()).extracting(NotificationViews.SiteNotification::subjectId)
                .containsExactlyInAnyOrder(transferSubject, feedbackSubject);
        assertThat(pageB.total()).isEqualTo(1);
        assertThat(pageB.items()).singleElement().satisfies(item -> {
            assertThat(item.subjectId()).isEqualTo(transferSubject);
            assertThat(item.transferId()).isEqualTo(transferId);
        });
        assertThat(queries.list(UUID.randomUUID(), false, 1, 20).total()).isZero();
        assertThat(queries.unreadCount(recipientA).unreadCount()).isEqualTo(2);
        assertThat(queries.unreadCount(recipientB).unreadCount()).isEqualTo(1);
        var transferViewA = pageA.items().stream()
                .filter(item -> item.subjectId().equals(transferSubject)).findFirst().orElseThrow();
        assertThat(transferViewA.eventType()).isEqualTo(NotificationEvents.COURSE_TRANSFER_REQUESTED);
        assertThat(transferViewA.transferId()).isEqualTo(transferId);
        assertThat(transferViewA.summary()).isEqualTo("收到课程维护事项移交请求");
        assertThat(transferViewA.readAt()).isNull();
        var feedbackViewA = pageA.items().stream()
                .filter(item -> item.subjectId().equals(feedbackSubject)).findFirst().orElseThrow();
        assertThat(feedbackViewA.subjectId()).isEqualTo(feedbackSubject);
        assertThat(feedbackViewA.transferId()).isNull();
        assertThat(feedbackViewA.summary()).isEqualTo("你的反馈已回复");

        assertThatThrownBy(() -> queries.markRead(recipientB, transferViewA.notificationId()))
                .isInstanceOfSatisfying(NotificationFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("NOTIFICATION_NOT_FOUND");
                });
        NotificationViews.SiteNotificationRead firstRead =
                queries.markRead(recipientA, transferViewA.notificationId());
        Instant stableReadAt = firstRead.readAt();
        assertThat(stableReadAt).isNotNull();
        assertThat(queries.markRead(recipientA, transferViewA.notificationId()).readAt())
                .isEqualTo(stableReadAt);
        assertThat(queries.unreadCount(recipientA).unreadCount()).isEqualTo(1);
        assertThat(queries.list(recipientA, true, 1, 20).total()).isEqualTo(1);

        Instant stableCreatedAt = notificationRow(scenario.jdbc(), transferViewA.notificationId()).createdAt();
        Instant stableDeliveredAt = outboxRow(scenario.jdbc(), transferIntentId).deliveredAt();
        assertThat(stableCreatedAt).isNotNull();

        // Row-level redelivery repairs/inserts idempotently without touching read state or delivered_at.
        scenario.transactions().executeWithoutResult(status -> scenario.inbox().deliver(transferIntentId, 1));
        assertStableRedelivery(scenario.jdbc(), queries, transferIntentId, transferViewA.notificationId(),
                recipientA, stableReadAt, stableCreatedAt, stableDeliveredAt, 3);

        // Transport replay of the same message is absorbed by the root receipt.
        MessageEnvelope transferEnvelope = delivered.stream()
                .filter(envelope -> envelope.eventOrTaskId().equals(transferIntentId))
                .findFirst().orElseThrow();
        RabbitPublisher.Outcome replayOutcome = new RabbitPublisher(scenario.publisher()).publish(
                NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY,
                transferEnvelope.messageId(), new MessageEnvelopeCodec().encode(transferEnvelope), Duration.ofSeconds(5));
        assertThat(replayOutcome).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        await("replayed notification envelope routed", Duration.ofSeconds(5), () ->
                drainEnvelopes(scenario.channel(), scenario.probe()).stream()
                        .anyMatch(envelope -> envelope.messageId().equals(transferEnvelope.messageId())));
        await("notification queue drained", Duration.ofSeconds(5), () ->
                readyMessages(scenario.channel(), NotificationRoutes.INBOX_QUEUE) == 0);
        Thread.sleep(300);
        assertStableRedelivery(scenario.jdbc(), queries, transferIntentId, transferViewA.notificationId(),
                recipientA, stableReadAt, stableCreatedAt, stableDeliveredAt, 3);
        assertThat(count(scenario.jdbc(), """
                SELECT count(*) FROM public.event_consumer_receipt WHERE receipt_state = 'COMPLETED'
                """)).isEqualTo(2);

        // Re-registering the same source key leaves the committed intent and delivery untouched.
        scenario.transactions().executeWithoutResult(status -> scenario.registration().register(transferIntent));
        Thread.sleep(300);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification_outbox")).isEqualTo(2);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.async_outbox")).isEqualTo(2);
        assertThat(count(scenario.jdbc(), "SELECT count(*) FROM public.notification")).isEqualTo(3);
        assertThat(awaitEnvelopes(scenario.channel(), scenario.probe(), Duration.ofMillis(300))).isEmpty();
    }

    private static void assertStableRedelivery(JdbcTemplate jdbc, NotificationQueryService queries,
            UUID intentId, UUID notificationId, UUID recipientId, Instant stableReadAt, Instant stableCreatedAt,
            Instant stableDeliveredAt, int expectedNotifications) {
        assertThat(count(jdbc, "SELECT count(*) FROM public.notification"))
                .isEqualTo(expectedNotifications);
        NotificationRow row = notificationRow(jdbc, notificationId);
        assertThat(row.createdAt()).isEqualTo(stableCreatedAt);
        assertThat(row.readAt()).isEqualTo(stableReadAt);
        assertThat(queries.markRead(recipientId, notificationId).readAt()).isEqualTo(stableReadAt);
        NotificationViews.SiteNotificationPage page = queries.list(recipientId, false, 1, 20);
        var item = page.items().stream()
                .filter(candidate -> candidate.notificationId().equals(notificationId))
                .findFirst().orElseThrow();
        assertThat(item.readAt()).isEqualTo(stableReadAt);
        OutboxRow intent = outboxRow(jdbc, intentId);
        assertThat(intent.deliveryState()).isEqualTo("SENT");
        assertThat(intent.dispatchNo()).isEqualTo(1);
        assertThat(intent.attemptCount()).isZero();
        assertThat(intent.lastErrorCode()).isNull();
        assertThat(intent.deliveredAt()).isEqualTo(stableDeliveredAt);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source,
            NotificationAccountFixture accounts, NotificationEvidenceFixture evidence) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(DataSource.class, () -> source);
        context.registerBean(NotificationAccountFixture.class, () -> accounts);
        context.registerBean(MaterialPorts.class, () -> mock(MaterialPorts.class));
        context.registerBean(PublicationPort.class, () -> mock(PublicationPort.class));
        context.registerBean(NotificationEvidenceFixture.class, () -> evidence);
        context.register(NotificationItConfiguration.class, BusinessItConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @ComponentScan(basePackages = "io.github.iy88.project2.notification",
            excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "io[.]github[.]iy88[.]project2[.]notification[.](runtime|web)[.].*"))
    static class NotificationItConfiguration {
        @Bean
        static PersistenceExceptionTranslationPostProcessor persistenceExceptionTranslation() {
            return new PersistenceExceptionTranslationPostProcessor();
        }
        @Bean
        static PersistenceAnnotationBeanPostProcessor persistenceAnnotationBeanPostProcessor() {
            return new PersistenceAnnotationBeanPostProcessor();
        }
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPersistenceProvider(new HibernatePersistenceProvider());
            factory.setPackagesToScan("io.github.iy88.project2.notification",
                    "io.github.iy88.project2.postgresql", "io.github.iy88.project2.course",
                    "io.github.iy88.project2.feedback");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
                    "hibernate.physical_naming_strategy",
                    "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl",
                    "hibernate.connection.provider_disables_autocommit", "false"));
            return factory;
        }

        @Bean
        @Primary
        EntityManager entityManager(EntityManagerFactory factory) {
            return SharedEntityManagerCreator.createSharedEntityManager(factory);
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean
        RuntimeStateStore runtimeStateStore(EntityManager entities) {
            return new JpaRuntimeStateStore(entities);
        }

        @Bean
        PostgresOutboxNotification postgresOutboxNotification(EntityManager entities) {
            return new PostgresOutboxNotification(entities);
        }

        @Bean
        OutboxStore outboxStore(EntityManager entities, PostgresOutboxNotification notifications,
                PlatformTransactionManager transactions) {
            return new JpaOutboxStore(entities, notifications, transactions);
        }

        @Bean
        ConsumerReceiptStore consumerReceiptStore(EntityManager entities) {
            return new JpaConsumerReceiptStore(entities);
        }

        @Bean
        TransactionRunner transactionRunner(PlatformTransactionManager transactions) {
            return new SpringTransactionRunner(transactions);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.feedback"},
            excludeFilters = {
                @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = Configuration.class),
                @ComponentScan.Filter(type = FilterType.REGEX,
                        pattern = "io[.]github[.]iy88[.]project2[.](course[.](CoursePortsAdapter|CourseCoverService"
                                + "|CoursePublicationService|web[.].*"
                                + "|publication[.].*)|feedback[.]web[.].*)")
            })
    static class BusinessItConfiguration {
    }

    private static PostgresNotificationListener listenerOf(NotificationMessaging messaging) {
        try {
            var field = NotificationMessaging.class.getDeclaredField("listener");
            field.setAccessible(true);
            return (PostgresNotificationListener) field.get(messaging);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void declareQueue(Channel channel, String queue, String routingKey) throws IOException {
        channel.queueDeclare(queue, true, false, false, null);
        channel.queueBind(queue, NotificationRoutes.EXCHANGE, routingKey);
    }

    private static List<MessageEnvelope> drainEnvelopes(Channel channel, String queue) {
        var codec = new MessageEnvelopeCodec();
        List<MessageEnvelope> messages = new ArrayList<>();
        try {
            GetResponse delivery;
            while ((delivery = channel.basicGet(queue, true)) != null) {
                messages.add(codec.decode(delivery.getBody()));
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read notification probe queue", failure);
        }
        return messages;
    }

    private static int readyMessages(Channel channel, String queue) {
        try {
            return channel.queueDeclarePassive(queue).getMessageCount();
        } catch (IOException failure) {
            throw new IllegalStateException("Could not inspect notification queue", failure);
        }
    }

    private static List<MessageEnvelope> awaitEnvelopes(Channel channel, String queue, Duration timeout)
            throws Exception {
        List<MessageEnvelope> messages = new ArrayList<>();
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            messages.addAll(drainEnvelopes(channel, queue));
            if (!messages.isEmpty()) {
                Instant quietDeadline = Instant.now().plusMillis(100);
                while (Instant.now().isBefore(quietDeadline)) {
                    List<MessageEnvelope> extra = drainEnvelopes(channel, queue);
                    if (extra.isEmpty()) {
                        Thread.sleep(20);
                    } else {
                        messages.addAll(extra);
                    }
                }
                return messages;
            }
            Thread.sleep(20);
        }
        return messages;
    }

    private static UUID intentId(JdbcTemplate jdbc, String subjectType, UUID subjectId, String eventKey) {
        return jdbc.queryForObject("""
                SELECT id FROM public.notification_outbox
                WHERE subject_type = ? AND subject_id = ? AND event_key = ?
                """, (row, index) -> UUID.fromString(row.getString(1)), subjectType, subjectId, eventKey);
    }

    private static OutboxRow outboxRow(JdbcTemplate jdbc, UUID intentId) {
        return jdbc.queryForObject("""
                SELECT subject_type, subject_id, event_key, event_type, occurred_at,
                       array_to_string(recipient_ids, ',') AS recipient_ids,
                       transfer_id, delivery_state, dispatch_no, attempt_count, delivered_at, last_error_code
                FROM public.notification_outbox WHERE id = ?
                """, (row, index) -> new OutboxRow(
                row.getString("subject_type"),
                UUID.fromString(row.getString("subject_id")),
                row.getString("event_key"),
                row.getString("event_type"),
                instant(row, "occurred_at"),
                recipientIds(row.getString("recipient_ids")),
                nullableUuid(row.getString("transfer_id")),
                row.getString("delivery_state"),
                row.getInt("dispatch_no"),
                row.getInt("attempt_count"),
                instant(row, "delivered_at"),
                row.getString("last_error_code")), intentId);
    }

    private static UUID nullableUuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }

    private static NotificationRow notificationRow(JdbcTemplate jdbc, UUID notificationId) {
        return jdbc.queryForObject("""
                SELECT id, outbox_id, recipient_id, summary, created_at, read_at
                FROM public.notification WHERE id = ?
                """, (row, index) -> notificationRow(row), notificationId);
    }

    private static List<NotificationRow> notificationRows(JdbcTemplate jdbc) {
        return jdbc.query("""
                SELECT id, outbox_id, recipient_id, summary, created_at, read_at
                FROM public.notification ORDER BY created_at, id
                """, (row, index) -> notificationRow(row));
    }

    private static NotificationRow notificationRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new NotificationRow(UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("outbox_id")),
                UUID.fromString(row.getString("recipient_id")),
                row.getString("summary"),
                instant(row, "created_at"),
                instant(row, "read_at"));
    }

    private static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static List<UUID> recipientIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(",", -1)).map(UUID::fromString).toList();
    }

    private static long count(JdbcTemplate jdbc, String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static void await(String description, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(Duration.ofMillis(25));
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Notification integration wait was interrupted", interrupted);
        }
    }

    private record OutboxRow(String subjectType, UUID subjectId, String eventKey, String eventType,
            Instant occurredAt, List<UUID> recipients, UUID transferId, String deliveryState, int dispatchNo,
            int attemptCount, Instant deliveredAt, String lastErrorCode) { }

    private record NotificationRow(UUID id, UUID outboxId, UUID recipientId, String summary, Instant createdAt,
            Instant readAt) { }

}
