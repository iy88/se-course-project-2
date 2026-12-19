package io.github.iy88.project2.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class NotificationEventCatalogTest {
    private static final UUID SUBJECT = UUID.randomUUID();
    private static final UUID RECIPIENT_A = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID RECIPIENT_B = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-04T12:00:00.123456789Z");

    @Test
    void normalizesRecipientsAndTruncatesTimestampToDatabasePrecision() {
        NotificationEventCatalog.Normalized normalized = NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, " conclusion:3 ", NotificationEvents.FEEDBACK_REPLIED,
                OCCURRED_AT, Set.of(RECIPIENT_B, RECIPIENT_A), null));

        assertThat(normalized.recipientIds()).containsExactly(RECIPIENT_A, RECIPIENT_B);
        assertThat(normalized.occurredAt()).isEqualTo(Instant.parse("2026-12-04T12:00:00.123456Z"));
        assertThat(normalized.eventKey()).isEqualTo("conclusion:3");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.FEEDBACK_REPLIED))
                .isEqualTo("你的反馈已回复");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_TRANSFER_REQUESTED))
                .isEqualTo("收到课程维护事项移交请求");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_REVIEW_SUBMITTED))
                .isEqualTo("有新的课程审核申请等待审核");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_CLAIMED))
                .isEqualTo("有课程维护事项已被接手");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_TRANSFER_RESOLVED))
                .isEqualTo("课程维护事项移交已有结果");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_PROGRESS_UPDATED))
                .isEqualTo("课程维护事项进展已更新");
        assertThat(NotificationEventCatalog.summaryFor(NotificationEvents.COURSE_COMPLETED))
                .isEqualTo("课程维护事项已办结");
    }

    @Test
    void transferIdIsRequiredOnlyForCourseTransferRequests() {
        UUID transferId = UUID.randomUUID();
        NotificationEventCatalog.Normalized transfer = NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, SUBJECT, "history:3",
                NotificationEvents.COURSE_TRANSFER_REQUESTED, OCCURRED_AT, Set.of(RECIPIENT_A), transferId));
        assertThat(transfer.transferId()).isEqualTo(transferId);

        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, SUBJECT, "history:3",
                NotificationEvents.COURSE_TRANSFER_REQUESTED, OCCURRED_AT, Set.of(RECIPIENT_A), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_MAINTENANCE_ITEM, SUBJECT, "history:3",
                NotificationEvents.COURSE_POOL_AVAILABLE, OCCURRED_AT, Set.of(RECIPIENT_A), transferId)))
                .isInstanceOf(IllegalArgumentException.class);
        NotificationEventCatalog.Normalized review = NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_REVIEW_REQUEST, SUBJECT, "submitted",
                NotificationEvents.COURSE_REVIEW_SUBMITTED, OCCURRED_AT, Set.of(RECIPIENT_A), null));
        assertThat(review.subjectType()).isEqualTo(NotificationEvents.COURSE_REVIEW_REQUEST);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_REVIEW_REQUEST, SUBJECT, "submitted",
                NotificationEvents.COURSE_REVIEW_SUBMITTED, OCCURRED_AT, Set.of(RECIPIENT_A), transferId)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.COURSE_REVIEW_REQUEST, SUBJECT, "submitted",
                NotificationEvents.COURSE_CLAIMED, OCCURRED_AT, Set.of(RECIPIENT_A), null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsUnknownCombinationsMissingRecipientsAndBlankFields() {
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, "created", NotificationEvents.COURSE_ASSIGNED,
                OCCURRED_AT, Set.of(RECIPIENT_A), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, "created", NotificationEvents.FEEDBACK_ADMIN_FALLBACK,
                OCCURRED_AT, Set.of(), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.FEEDBACK, SUBJECT, " ", NotificationEvents.FEEDBACK_ADMIN_FALLBACK,
                OCCURRED_AT, Set.of(RECIPIENT_A), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.normalize(new NotificationIntent(
                NotificationEvents.FEEDBACK, null, "created", NotificationEvents.FEEDBACK_ADMIN_FALLBACK,
                OCCURRED_AT, Set.of(RECIPIENT_A), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationEventCatalog.summaryFor("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
