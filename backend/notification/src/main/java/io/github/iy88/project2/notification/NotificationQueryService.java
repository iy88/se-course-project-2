package io.github.iy88.project2.notification;

import io.github.iy88.project2.notification.NotificationViews.SiteNotification;
import io.github.iy88.project2.notification.NotificationViews.SiteNotificationPage;
import io.github.iy88.project2.notification.NotificationViews.SiteNotificationRead;
import io.github.iy88.project2.notification.NotificationViews.SiteNotificationUnread;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Own-recipient notification reads and single-read transition. */
@Service
public class NotificationQueryService {
    private final EntityManager entities;
    private final Clock clock;

    public NotificationQueryService(EntityManager entities, Clock clock) {
        this.entities = Objects.requireNonNull(entities);
        this.clock = Objects.requireNonNull(clock);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SiteNotificationPage list(UUID recipientId, boolean unreadOnly, int page, int size) {
        if (recipientId == null || page < 1 || size < 1) {
            throw new IllegalArgumentException("Invalid notification query");
        }
        String filter = " WHERE n.recipientId = :recipientId" + (unreadOnly ? " AND n.readAt IS NULL" : "");
        Long count = entities.createQuery("SELECT count(n) FROM NotificationEntity n" + filter, Long.class)
                .setParameter("recipientId", recipientId).getSingleResult();
        long total = count == null ? 0L : count;
        long offset = (long) (page - 1) * size;
        if (offset > Integer.MAX_VALUE || offset >= total) {
            return new SiteNotificationPage(List.of(), total, page, size);
        }
        List<Object[]> rows = entities.createQuery("""
                SELECT n.id, o.subjectType, o.subjectId, o.eventType, o.transferId, n.summary,
                       n.createdAt, n.readAt
                FROM NotificationEntity n, NotificationOutboxEntity o
                WHERE n.outboxId = o.id AND n.recipientId = :recipientId
                """ + (unreadOnly ? " AND n.readAt IS NULL" : "") + """
                 ORDER BY n.createdAt DESC, n.id DESC
                """, Object[].class)
                .setParameter("recipientId", recipientId)
                .setFirstResult(Math.toIntExact(offset))
                .setMaxResults(size)
                .getResultList();
        List<SiteNotification> items = rows.stream().map(NotificationQueryService::view).toList();
        return new SiteNotificationPage(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public SiteNotificationUnread unreadCount(UUID recipientId) {
        if (recipientId == null) {
            throw new IllegalArgumentException("recipientId is required");
        }
        Long count = entities.createQuery("""
                SELECT count(n) FROM NotificationEntity n
                WHERE n.recipientId = :recipientId AND n.readAt IS NULL
                """, Long.class).setParameter("recipientId", recipientId).getSingleResult();
        return new SiteNotificationUnread(count == null ? 0L : count);
    }

    @Transactional
    public SiteNotificationRead markRead(UUID recipientId, UUID notificationId) {
        if (recipientId == null || notificationId == null) {
            throw NotificationFailure.notFound();
        }
        NotificationEntity notification = entities.find(NotificationEntity.class, notificationId);
        if (notification == null || !recipientId.equals(notification.recipientId())) {
            throw NotificationFailure.notFound();
        }
        if (notification.readAt() != null) {
            return new SiteNotificationRead(notificationId, notification.readAt());
        }
        Instant candidate = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (candidate.isBefore(notification.createdAt())) {
            candidate = notification.createdAt();
        }
        int updated = entities.createQuery("""
                UPDATE NotificationEntity n SET n.readAt = :readAt
                WHERE n.id = :id AND n.recipientId = :recipientId AND n.readAt IS NULL
                """)
                .setParameter("readAt", candidate)
                .setParameter("id", notificationId)
                .setParameter("recipientId", recipientId)
                .executeUpdate();
        if (updated == 1) {
            return new SiteNotificationRead(notificationId, candidate);
        }
        Instant existing = entities.createQuery("""
                SELECT n.readAt FROM NotificationEntity n
                WHERE n.id = :id AND n.recipientId = :recipientId
                """, Instant.class)
                .setParameter("id", notificationId)
                .setParameter("recipientId", recipientId)
                .getSingleResult();
        if (existing == null) {
            throw NotificationFailure.notFound();
        }
        return new SiteNotificationRead(notificationId, existing);
    }

    private static SiteNotification view(Object[] row) {
        UUID id = (UUID) row[0];
        String subjectType = (String) row[1];
        UUID subjectId = (UUID) row[2];
        String eventType = (String) row[3];
        UUID transferId = (UUID) row[4];
        String summary = (String) row[5];
        Instant createdAt = (Instant) row[6];
        Instant readAt = (Instant) row[7];
        UUID feedbackId = NotificationEvents.FEEDBACK.equals(subjectType) ? subjectId : null;
        UUID effectiveTransferId = NotificationEvents.COURSE_TRANSFER_REQUESTED.equals(eventType)
                ? transferId : null;
        return new SiteNotification(id, subjectType, subjectId, eventType, effectiveTransferId, feedbackId,
                summary, summary, createdAt, readAt != null, readAt);
    }
}
