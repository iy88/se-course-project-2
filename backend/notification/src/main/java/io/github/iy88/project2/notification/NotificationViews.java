package io.github.iy88.project2.notification;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire projections for NT-01 to NT-03, matching the published OpenAPI schemas. */
public final class NotificationViews {
    private NotificationViews() {
    }

    public record SiteNotification(
            UUID notificationId,
            String subjectType,
            UUID subjectId,
            String eventType,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID transferId,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID feedbackId,
            String summary,
            String reason,
            Instant createdAt,
            boolean read,
            Instant readAt) { }

    public record SiteNotificationPage(List<SiteNotification> items, long total, int page, int size) { }

    public record SiteNotificationUnread(long unreadCount) { }

    public record SiteNotificationRead(UUID notificationId, Instant readAt) { }
}
