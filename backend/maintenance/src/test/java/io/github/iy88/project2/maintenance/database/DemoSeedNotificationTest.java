package io.github.iy88.project2.maintenance.database;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DemoSeedNotificationTest {
    @Test
    void seedNotificationSummariesCoverEveryExtendedEventType() {
        assertThat(DemoContext.NOTIFICATION_SUMMARIES)
                .containsEntry("COURSE_REVIEW_SUBMITTED", "有新的课程审核申请等待审核")
                .containsEntry("COURSE_CLAIMED", "有课程维护事项已被接手")
                .containsEntry("COURSE_TRANSFER_RESOLVED", "课程维护事项移交已有结果")
                .containsEntry("COURSE_PROGRESS_UPDATED", "课程维护事项进展已更新")
                .containsEntry("COURSE_COMPLETED", "课程维护事项已办结")
                .containsKeys(NotificationEvents.COURSE_POOL_AVAILABLE,
                        NotificationEvents.COURSE_ADMIN_FALLBACK,
                        NotificationEvents.COURSE_TRANSFER_REQUESTED,
                        NotificationEvents.COURSE_ASSIGNED,
                        NotificationEvents.FEEDBACK_ADMIN_FALLBACK,
                        NotificationEvents.FEEDBACK_DISPUTED,
                        NotificationEvents.FEEDBACK_TRANSFER_REQUESTED,
                        NotificationEvents.FEEDBACK_ASSIGNED,
                        NotificationEvents.FEEDBACK_REPLIED);
    }

    @Test
    void demoRegistrationCapturesReviewIntentWithoutTouchingRealMessaging() {
        var settings = new DatabaseSettings("jdbc:postgresql://127.0.0.1:1/demo", "seed", "unused", "dev",
                "owner", "unused-owner", "topology", Duration.ofDays(1));
        var context = new DemoContext(settings, new ExternalSettings(new Properties()), UUID.randomUUID());
        UUID admin = UUID.randomUUID();
        UUID teacher = UUID.randomUUID();
        context.accounts.put("admin", new DemoContext.AccountInfo(admin, "管理员", "ADMIN"));
        context.accounts.put("teacher", new DemoContext.AccountInfo(teacher, "教师", "TEACHER"));
        UUID requestId = UUID.randomUUID();
        Instant submittedAt = Instant.parse("2026-12-04T12:00:00Z");
        var registration = new DemoSeedConfiguration().notificationRegistration(context);

        registration.register(new NotificationIntent(NotificationEvents.COURSE_REVIEW_REQUEST, requestId,
                "submitted", NotificationEvents.COURSE_REVIEW_SUBMITTED, submittedAt, Set.of(admin, teacher), null));
        registration.register(new NotificationIntent(NotificationEvents.COURSE_REVIEW_REQUEST, requestId,
                "submitted", NotificationEvents.COURSE_REVIEW_SUBMITTED, submittedAt, Set.of(admin), null));

        assertThat(context.queuedNotificationCount()).isEqualTo(1);
        assertThat(context.activeAdministratorIds()).containsExactly(admin);
        assertThat(context.includingAdministrators("teacher")).containsExactly(admin, teacher);
    }
}
