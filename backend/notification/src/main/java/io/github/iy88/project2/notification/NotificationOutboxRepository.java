package io.github.iy88.project2.notification;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

/** Persistence of notification intents, inbox rows, and delivery diagnostics. */
@Repository
class NotificationOutboxRepository {
    private final EntityManager em;

    NotificationOutboxRepository(EntityManager em) {
        this.em = Objects.requireNonNull(em);
    }

    /** The source-key insert is an atomic unique-key claim; JPQL lacks INSERT ... ON CONFLICT. */
    boolean insertIntent(UUID id, NotificationEventCatalog.Normalized intent, Instant createdAt) {
        String recipients = recipientArrayLiteral(intent.recipientIds());
        boolean hasTransfer = intent.transferId() != null;
        String sql = hasTransfer ? """
                INSERT INTO public.notification_outbox (
                    id, subject_type, subject_id, event_key, event_type, occurred_at, recipient_ids,
                    transfer_id, created_at, delivery_state, dispatch_no, attempt_count,
                    delivered_at, last_error_code
                ) VALUES (:id, :subjectType, :subjectId, :eventKey, :eventType, :occurredAt,
                    CAST(:recipientIds AS uuid[]), CAST(:transferId AS uuid), :createdAt,
                    'PENDING', 1, 0, NULL, NULL)
                ON CONFLICT (subject_type, subject_id, event_key) DO NOTHING
                """ : """
                INSERT INTO public.notification_outbox (
                    id, subject_type, subject_id, event_key, event_type, occurred_at, recipient_ids,
                    transfer_id, created_at, delivery_state, dispatch_no, attempt_count,
                    delivered_at, last_error_code
                ) VALUES (:id, :subjectType, :subjectId, :eventKey, :eventType, :occurredAt,
                    CAST(:recipientIds AS uuid[]), NULL, :createdAt, 'PENDING', 1, 0, NULL, NULL)
                ON CONFLICT (subject_type, subject_id, event_key) DO NOTHING
                """;
        var query = em.createNativeQuery(sql)
                .setParameter("id", id)
                .setParameter("subjectType", intent.subjectType())
                .setParameter("subjectId", intent.subjectId())
                .setParameter("eventKey", intent.eventKey())
                .setParameter("eventType", intent.eventType())
                .setParameter("occurredAt", Timestamp.from(intent.occurredAt()))
                .setParameter("recipientIds", recipients)
                .setParameter("createdAt", Timestamp.from(createdAt));
        if (hasTransfer) {
            query.setParameter("transferId", intent.transferId().toString());
        }
        return query.executeUpdate() == 1;
    }

    Optional<NotificationOutboxEntity> findBySourceKey(String subjectType, UUID subjectId, String eventKey) {
        return em.createQuery("""
                SELECT entity FROM NotificationOutboxEntity entity
                WHERE entity.subjectType = :subjectType AND entity.subjectId = :subjectId
                  AND entity.eventKey = :eventKey
                """, NotificationOutboxEntity.class)
                .setParameter("subjectType", subjectType)
                .setParameter("subjectId", subjectId)
                .setParameter("eventKey", eventKey)
                .getResultList().stream().findFirst();
    }

    Optional<NotificationOutboxEntity> find(UUID id) {
        return Optional.ofNullable(em.find(NotificationOutboxEntity.class, id));
    }

    Optional<NotificationOutboxEntity> lock(UUID id) {
        return Optional.ofNullable(em.find(NotificationOutboxEntity.class, id, LockModeType.PESSIMISTIC_WRITE));
    }

    List<UUID> recipientIds(UUID outboxId) {
        String raw = em.createNativeQuery("""
                SELECT array_to_string(recipient_ids, ',') FROM public.notification_outbox WHERE id = :id
                """).setParameter("id", outboxId).getSingleResult().toString();
        if (raw.isBlank()) {
            return List.of();
        }
        List<UUID> recipientIds = new ArrayList<>();
        for (String part : raw.split(",", -1)) {
            recipientIds.add(UUID.fromString(part));
        }
        return List.copyOf(recipientIds);
    }

    void insertNotification(UUID id, UUID outboxId, UUID recipientId, String summary, Instant createdAt) {
        em.createNativeQuery("""
                INSERT INTO public.notification (id, outbox_id, recipient_id, summary, created_at, read_at)
                VALUES (:id, :outboxId, :recipientId, :summary, :createdAt, NULL)
                ON CONFLICT (outbox_id, recipient_id) DO NOTHING
                """)
                .setParameter("id", id)
                .setParameter("outboxId", outboxId)
                .setParameter("recipientId", recipientId)
                .setParameter("summary", summary)
                .setParameter("createdAt", Timestamp.from(createdAt))
                .executeUpdate();
    }

    void markSent(UUID outboxId, int dispatchNo, Instant deliveredAt) {
        em.createNativeQuery("""
                UPDATE public.notification_outbox
                SET delivery_state = 'SENT', delivered_at = :deliveredAt, last_error_code = NULL
                WHERE id = :id AND dispatch_no = :dispatchNo AND delivery_state = 'PENDING'
                """)
                .setParameter("deliveredAt", Timestamp.from(deliveredAt))
                .setParameter("dispatchNo", dispatchNo)
                .setParameter("id", outboxId)
                .executeUpdate();
    }

    void markFailureScheduled(UUID outboxId, int expectedDispatchNo, int attemptCount, int nextDispatchNo,
            String errorCode) {
        em.createNativeQuery("""
                UPDATE public.notification_outbox
                SET delivery_state = 'PENDING', attempt_count = :attemptCount, dispatch_no = :nextDispatchNo,
                    last_error_code = :errorCode, delivered_at = NULL
                WHERE id = :id AND dispatch_no = :expectedDispatchNo AND delivery_state = 'PENDING'
                """)
                .setParameter("attemptCount", attemptCount)
                .setParameter("nextDispatchNo", nextDispatchNo)
                .setParameter("expectedDispatchNo", expectedDispatchNo)
                .setParameter("errorCode", errorCode)
                .setParameter("id", outboxId)
                .executeUpdate();
    }

    void markFailed(UUID outboxId, int expectedDispatchNo, int attemptCount, String errorCode) {
        em.createNativeQuery("""
                UPDATE public.notification_outbox
                SET delivery_state = 'FAILED', attempt_count = :attemptCount,
                    last_error_code = :errorCode, delivered_at = NULL
                WHERE id = :id AND dispatch_no = :expectedDispatchNo AND delivery_state = 'PENDING'
                """)
                .setParameter("attemptCount", attemptCount)
                .setParameter("errorCode", errorCode)
                .setParameter("expectedDispatchNo", expectedDispatchNo)
                .setParameter("id", outboxId)
                .executeUpdate();
    }

    void insertDeadLetter(UUID recoveryEpoch, UUID failedMessageId, UUID intentId, String errorCode,
            String diagnosticDigest, Instant discoveredAt) {
        boolean hasMessage = failedMessageId != null;
        String sql = hasMessage ? """
                INSERT INTO public.async_dead_letter_receipt (
                    recovery_epoch, message_id, dedupe_key, failure_origin, diagnostic_digest,
                    destination, routing_key, reason_code, discovered_at, reconciliation_state
                ) VALUES (:recoveryEpoch, CAST(:messageId AS uuid), :dedupeKey, 'notification.inbox',
                    :diagnosticDigest, 'project2.task', 'notification.inbox', 'NOTIFICATION_DELIVERY_EXHAUSTED',
                    :discoveredAt, 'PENDING')
                ON CONFLICT (recovery_epoch, dedupe_key, failure_origin) DO NOTHING
                """ : """
                INSERT INTO public.async_dead_letter_receipt (
                    recovery_epoch, message_id, dedupe_key, failure_origin, diagnostic_digest,
                    destination, routing_key, reason_code, discovered_at, reconciliation_state
                ) VALUES (:recoveryEpoch, NULL, :dedupeKey, 'notification.inbox',
                    :diagnosticDigest, 'project2.task', 'notification.inbox', 'NOTIFICATION_DELIVERY_EXHAUSTED',
                    :discoveredAt, 'PENDING')
                ON CONFLICT (recovery_epoch, dedupe_key, failure_origin) DO NOTHING
                """;
        var query = em.createNativeQuery(sql)
                .setParameter("recoveryEpoch", recoveryEpoch)
                .setParameter("dedupeKey", intentId.toString())
                .setParameter("diagnosticDigest", diagnosticDigest)
                .setParameter("discoveredAt", Timestamp.from(discoveredAt));
        if (hasMessage) {
            query.setParameter("messageId", failedMessageId.toString());
        }
        query.executeUpdate();
    }

    private static String recipientArrayLiteral(List<UUID> recipientIds) {
        StringBuilder literal = new StringBuilder("{");
        for (int index = 0; index < recipientIds.size(); index++) {
            if (index > 0) {
                literal.append(',');
            }
            literal.append(recipientIds.get(index));
        }
        return literal.append('}').toString();
    }
}
