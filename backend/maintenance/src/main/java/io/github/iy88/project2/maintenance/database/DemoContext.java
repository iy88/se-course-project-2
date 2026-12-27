package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.postgresql.ds.PGSimpleDataSource;

final class DemoContext {
    static final Map<String, String> NOTIFICATION_SUMMARIES = Map.ofEntries(
            Map.entry("COURSE_REVIEW_SUBMITTED", "有新的课程审核申请等待审核"),
            Map.entry("COURSE_POOL_AVAILABLE", "有课程维护事项等待接手"),
            Map.entry("COURSE_ADMIN_FALLBACK", "有课程维护事项等待管理员处理"),
            Map.entry("COURSE_TRANSFER_REQUESTED", "收到课程维护事项移交请求"),
            Map.entry("COURSE_ASSIGNED", "有课程维护事项已指派给你"),
            Map.entry("COURSE_CLAIMED", "有课程维护事项已被接手"),
            Map.entry("COURSE_TRANSFER_RESOLVED", "课程维护事项移交已有结果"),
            Map.entry("COURSE_PROGRESS_UPDATED", "课程维护事项进展已更新"),
            Map.entry("COURSE_COMPLETED", "课程维护事项已办结"),
            Map.entry("FEEDBACK_ADMIN_FALLBACK", "有一条资料内容反馈交由管理员处理"),
            Map.entry("FEEDBACK_DISPUTED", "有反馈异议等待管理员处理"),
            Map.entry("FEEDBACK_TRANSFER_REQUESTED", "收到反馈移交申请"),
            Map.entry("FEEDBACK_ASSIGNED", "有一条反馈已分派给你处理"),
            Map.entry("FEEDBACK_REPLIED", "你的反馈已回复"));

    final PGSimpleDataSource dataSource;
    final JdbcTemplate jdbc;
    final ExternalSettings external;
    final UUID recoveryEpoch;
    final Instant now;
    final Map<String, AccountInfo> accounts = new LinkedHashMap<>();
    final Map<String, MaterialRef> materials = new LinkedHashMap<>();
    final Map<String, CoverRef> covers = new LinkedHashMap<>();
    Map<String, DemoCourseCatalog.Entry> catalog = Map.of();
    final Map<String, CourseRef> courses = new LinkedHashMap<>();
    private final Map<String, PendingNotification> notifications = new LinkedHashMap<>();
    private final Instant timelineStart;
    private long tick;

    DemoContext(DatabaseSettings settings, ExternalSettings external, UUID recoveryEpoch) {
        this.dataSource = settings.dataSource();
        this.jdbc = new JdbcTemplate(dataSource);
        this.external = external;
        this.recoveryEpoch = recoveryEpoch;
        this.now = Instant.now();
        this.timelineStart = now.minus(Duration.ofMinutes(5));
    }

    UUID id(String key) {
        return UUID.nameUUIDFromBytes(("project2.demo:" + key).getBytes(StandardCharsets.UTF_8));
    }

    Instant next() {
        tick++;
        return timelineStart.plusMillis(tick * 100L);
    }

    AccountInfo account(String key) {
        AccountInfo info = accounts.get(key);
        if (info == null) {
            throw new IllegalStateException("Unknown demo account: " + key);
        }
        return info;
    }

    List<UUID> activeAdministratorIds() {
        List<UUID> ids = new ArrayList<>();
        for (AccountInfo account : accounts.values()) {
            if ("ADMIN".equals(account.roleUpper())) {
                ids.add(account.id());
            }
        }
        ids.sort(UUID::compareTo);
        return List.copyOf(ids);
    }

    List<UUID> includingAdministrators(String... accountKeys) {
        LinkedHashSet<UUID> ids = new LinkedHashSet<>(activeAdministratorIds());
        for (String key : accountKeys) {
            ids.add(account(key).id());
        }
        return List.copyOf(ids);
    }

    void notify(String subjectType, UUID subjectId, String eventKey, String eventType, Instant occurredAt,
            Collection<UUID> recipientIds, UUID transferId) {
        if (recipientIds == null || recipientIds.isEmpty()) {
            return;
        }
        List<UUID> sorted = new ArrayList<>(recipientIds);
        sorted.sort(UUID::compareTo);
        List<UUID> unique = new ArrayList<>();
        for (UUID id : sorted) {
            if (unique.isEmpty() || !unique.getLast().equals(id)) {
                unique.add(id);
            }
        }
        String dedupe = subjectType + "|" + subjectId + "|" + eventKey;
        notifications.putIfAbsent(dedupe, new PendingNotification(subjectType, subjectId, eventKey, eventType,
                occurredAt, List.copyOf(unique), transferId));
    }

    int insert(String sql, Object... arguments) {
        return jdbc.update(sql, arguments);
    }

    void insertNotifications() {
        for (PendingNotification notification : notifications.values()) {
            if (notification.recipientIds().isEmpty()) {
                continue;
            }
            String summary = NOTIFICATION_SUMMARIES.get(notification.eventType());
            if (summary == null) {
                throw new IllegalStateException("Unknown notification event: " + notification.eventType());
            }
            UUID outboxId = id("notification-outbox:" + notification.subjectType() + ":"
                    + notification.subjectId() + ":" + notification.eventKey());
            insert("""
                    INSERT INTO public.notification_outbox (
                        id, subject_type, subject_id, event_key, event_type, occurred_at, recipient_ids,
                        transfer_id, created_at, delivery_state, dispatch_no, attempt_count,
                        delivered_at, last_error_code
                    ) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS uuid[]), ?, ?, 'SENT', 1, 0, ?, NULL)
                    ON CONFLICT DO NOTHING
                    """, outboxId, notification.subjectType(), notification.subjectId(), notification.eventKey(),
                    notification.eventType(), ts(notification.occurredAt()),
                    uuidArray(notification.recipientIds()), notification.transferId(),
                    ts(notification.occurredAt()), ts(notification.occurredAt()));
            UUID storedOutboxId = jdbc.queryForObject("""
                    SELECT id FROM public.notification_outbox
                    WHERE subject_type = ? AND subject_id = ? AND event_key = ?
                    """, UUID.class, notification.subjectType(), notification.subjectId(),
                    notification.eventKey());
            for (UUID recipient : notification.recipientIds()) {
                UUID notificationId = id("notification:" + storedOutboxId + ":" + recipient);
                insert("""
                        INSERT INTO public.notification (
                            id, outbox_id, recipient_id, summary, created_at, read_at
                        ) VALUES (?, ?, ?, ?, ?, NULL)
                        ON CONFLICT DO NOTHING
                        """, notificationId, storedOutboxId, recipient, summary,
                        ts(notification.occurredAt()));
            }
        }
    }

    int queuedNotificationCount() {
        return notifications.size();
    }

    static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    static String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    static String digestParts(List<String> parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                sha.update(part.getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
            }
            return "sha256:" + HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    private static String uuidArray(List<UUID> ids) {
        StringBuilder builder = new StringBuilder("{");
        for (int index = 0; index < ids.size(); index++) {
            if (index > 0) {
                builder.append(',');
            }
            builder.append(ids.get(index));
        }
        return builder.append('}').toString();
    }

    record AccountInfo(UUID id, String name, String roleUpper) {
        String roleLower() {
            return roleUpper.toLowerCase(java.util.Locale.ROOT);
        }
    }

    record MaterialRef(UUID materialId, UUID versionId, UUID fileId, UUID objectId, String fileName,
            String name, String mediaType, long sizeBytes, int versionNo) { }

    record CourseRef(UUID courseId, UUID draftContentId, Map<String, UUID> contentIds,
            List<ChapterRef> chapters, Map<UUID, List<ReferenceRef>> referencesBySection) { }

    record ChapterRef(UUID chapterId, List<UUID> sectionIds) { }

    record ReferenceRef(UUID referenceId, String materialKey, String displayMode) { }

    private record PendingNotification(String subjectType, UUID subjectId, String eventKey, String eventType,
            Instant occurredAt, List<UUID> recipientIds, UUID transferId) { }

    record CoverRef(String objectKey, String mediaType) { }
}
