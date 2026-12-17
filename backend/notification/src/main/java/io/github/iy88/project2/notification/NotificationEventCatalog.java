package io.github.iy88.project2.notification;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Validates source/event combinations and supplies the fixed server-side summary templates. */
final class NotificationEventCatalog {
    private static final int MAX_EVENT_KEY_LENGTH = 200;

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            NotificationEvents.COURSE_MAINTENANCE_ITEM, Set.of(
                    NotificationEvents.COURSE_POOL_AVAILABLE,
                    NotificationEvents.COURSE_ADMIN_FALLBACK,
                    NotificationEvents.COURSE_TRANSFER_REQUESTED,
                    NotificationEvents.COURSE_ASSIGNED),
            NotificationEvents.FEEDBACK, Set.of(
                    NotificationEvents.FEEDBACK_ADMIN_FALLBACK,
                    NotificationEvents.FEEDBACK_DISPUTED,
                    NotificationEvents.FEEDBACK_TRANSFER_REQUESTED,
                    NotificationEvents.FEEDBACK_ASSIGNED,
                    NotificationEvents.FEEDBACK_REPLIED));

    private static final Map<String, String> SUMMARIES = Map.of(
            NotificationEvents.COURSE_POOL_AVAILABLE, "有课程维护事项等待接手",
            NotificationEvents.COURSE_ADMIN_FALLBACK, "有课程维护事项等待管理员处理",
            NotificationEvents.COURSE_TRANSFER_REQUESTED, "收到课程维护事项移交请求",
            NotificationEvents.COURSE_ASSIGNED, "有课程维护事项已指派给你",
            NotificationEvents.FEEDBACK_ADMIN_FALLBACK, "有一条资料内容反馈交由管理员处理",
            NotificationEvents.FEEDBACK_DISPUTED, "有反馈异议等待管理员处理",
            NotificationEvents.FEEDBACK_TRANSFER_REQUESTED, "收到反馈移交申请",
            NotificationEvents.FEEDBACK_ASSIGNED, "有一条反馈已分派给你处理",
            NotificationEvents.FEEDBACK_REPLIED, "你的反馈已回复");

    private NotificationEventCatalog() {
    }

    record Normalized(String subjectType, UUID subjectId, String eventKey, String eventType,
            Instant occurredAt, List<UUID> recipientIds, UUID transferId) { }

    static Normalized normalize(NotificationIntent intent) {
        if (intent == null) {
            throw new IllegalArgumentException("Notification intent is required");
        }
        String subjectType = requiredText(intent.subjectType(), "subjectType");
        String eventType = requiredText(intent.eventType(), "eventType");
        Set<String> allowed = ALLOWED.get(subjectType);
        if (allowed == null || !allowed.contains(eventType)) {
            throw new IllegalArgumentException("Unsupported notification subject and event combination");
        }
        if (intent.subjectId() == null) {
            throw new IllegalArgumentException("subjectId is required");
        }
        String eventKey = requiredText(intent.eventKey(), "eventKey");
        if (eventKey.length() > MAX_EVENT_KEY_LENGTH) {
            throw new IllegalArgumentException("eventKey is too long");
        }
        if (intent.occurredAt() == null) {
            throw new IllegalArgumentException("occurredAt is required");
        }
        Instant occurredAt = intent.occurredAt().truncatedTo(ChronoUnit.MICROS);
        List<UUID> recipients = normalizeRecipients(intent.recipientIds());
        UUID transferId = intent.transferId();
        boolean transferEvent = NotificationEvents.COURSE_TRANSFER_REQUESTED.equals(eventType);
        if (transferEvent && transferId == null) {
            throw new IllegalArgumentException("transferId is required for transfer requests");
        }
        if (!transferEvent && transferId != null) {
            throw new IllegalArgumentException("transferId is only valid for transfer requests");
        }
        return new Normalized(subjectType, intent.subjectId(), eventKey, eventType, occurredAt,
                recipients, transferId);
    }

    static String summaryFor(String eventType) {
        String summary = SUMMARIES.get(eventType);
        if (summary == null) {
            throw new IllegalArgumentException("Unknown notification event type");
        }
        return summary;
    }

    private static String requiredText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.strip();
    }

    private static List<UUID> normalizeRecipients(Set<UUID> recipientIds) {
        if (recipientIds == null || recipientIds.isEmpty()) {
            throw new IllegalArgumentException("recipientIds must not be empty");
        }
        List<UUID> sorted = new ArrayList<>(recipientIds.size());
        for (UUID recipientId : recipientIds) {
            if (recipientId == null) {
                throw new IllegalArgumentException("recipientIds must not contain null");
            }
            sorted.add(recipientId);
        }
        Collections.sort(sorted);
        List<UUID> unique = new ArrayList<>(sorted.size());
        UUID previous = null;
        for (UUID recipientId : sorted) {
            if (!recipientId.equals(previous)) {
                unique.add(recipientId);
                previous = recipientId;
            }
        }
        return List.copyOf(unique);
    }
}
