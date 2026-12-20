package io.github.iy88.project2.postgresql;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

public class JpaOutboxStore implements OutboxStore {

    private static final String UNIQUE_KEY = """
            entity.recoveryEpoch = :recoveryEpoch AND entity.kind = :kind
            AND entity.eventOrTaskId = :eventOrTaskId AND entity.destination = :destination
            AND entity.dispatchNo = :dispatchNo
            """;

    private final EntityManager entities;
    private final PostgresOutboxNotification notifications;
    private final TransactionTemplate transactions;

    public JpaOutboxStore(EntityManager entities, PostgresOutboxNotification notifications,
            PlatformTransactionManager transactionManager) {
        this.entities = entities;
        this.notifications = notifications;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID persist(MessageIntent intent) {
        requireTransaction();
        MessageEnvelope envelope = intent.envelope();
        UUID messageId = envelope.messageId();
        // The unique outbox key is claimed atomically; JPQL cannot express INSERT ... ON CONFLICT.
        int inserted = entities.createNativeQuery("""
                INSERT INTO public.async_outbox (
                    message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                    source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                    dedupe_digest, correlation_id, causation_id, available_at, publish_state,
                    publish_attempts, next_publish_at
                ) VALUES (:messageId, :recoveryEpoch, :kind, :schemaVersion, :producer, :sourceType, :sourceId,
                    :sourceVersion, :eventOrTaskId, :destination, :routingKey, :dispatchNo, :payloadRef,
                    :dedupeDigest, :correlationId, :causationId, :availableAt, 'PENDING', 0, :nextPublishAt)
                ON CONFLICT (recovery_epoch, kind, event_or_task_id, destination, dispatch_no) DO NOTHING
                """)
                .setParameter("messageId", messageId)
                .setParameter("recoveryEpoch", envelope.recoveryEpoch())
                .setParameter("kind", envelope.kind().name())
                .setParameter("schemaVersion", envelope.schemaVersion())
                .setParameter("producer", envelope.producer())
                .setParameter("sourceType", envelope.sourceType())
                .setParameter("sourceId", envelope.sourceId())
                .setParameter("sourceVersion", envelope.sourceVersion())
                .setParameter("eventOrTaskId", envelope.eventOrTaskId())
                .setParameter("destination", envelope.destination())
                .setParameter("routingKey", envelope.routingKey())
                .setParameter("dispatchNo", envelope.dispatchNo())
                .setParameter("payloadRef", envelope.payloadRef())
                .setParameter("dedupeDigest", intent.dedupeDigest())
                .setParameter("correlationId", envelope.correlationId())
                .setParameter("causationId", envelope.causationId())
                .setParameter("availableAt", Timestamp.from(intent.availableAt()))
                .setParameter("nextPublishAt", Timestamp.from(intent.availableAt()))
                .executeUpdate();
        if (inserted == 1) {
            notifications.outboxChanged();
            return messageId;
        }
        var existing = entities.createQuery("SELECT entity FROM AsyncOutboxEntity entity WHERE " + UNIQUE_KEY,
                AsyncOutboxEntity.class)
                .setParameter("recoveryEpoch", envelope.recoveryEpoch())
                .setParameter("kind", envelope.kind())
                .setParameter("eventOrTaskId", envelope.eventOrTaskId())
                .setParameter("destination", envelope.destination())
                .setParameter("dispatchNo", envelope.dispatchNo())
                .getSingleResult();
        if (!intent.dedupeDigest().equals(existing.dedupeDigest())) {
            throw new IllegalStateException("Outbox unique key was reused with a different digest");
        }
        return existing.messageId();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
        requireLimit(limit);
        return entities.createQuery("""
                SELECT entity FROM AsyncOutboxEntity entity
                WHERE entity.recoveryEpoch = :recoveryEpoch AND entity.publishState = 'PENDING'
                  AND entity.nextPublishAt <= :now
                ORDER BY entity.nextPublishAt, entity.messageId
                """, AsyncOutboxEntity.class)
                .setParameter("recoveryEpoch", recoveryEpoch)
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList().stream()
                .map(JpaOutboxStore::record)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now) {
        requireLimit(limit);
        return entities.createQuery("""
                SELECT entity FROM AsyncOutboxEntity entity
                WHERE entity.recoveryEpoch = :recoveryEpoch AND entity.publishState = 'PENDING'
                  AND entity.destination = :destination AND entity.routingKey = :routingKey
                  AND entity.nextPublishAt <= :now
                ORDER BY entity.nextPublishAt, entity.messageId
                """, AsyncOutboxEntity.class)
                .setParameter("recoveryEpoch", recoveryEpoch)
                .setParameter("destination", route.destination())
                .setParameter("routingKey", route.routingKey())
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList().stream()
                .map(JpaOutboxStore::record)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route) {
        return entities.createQuery("""
                SELECT entity.nextPublishAt FROM AsyncOutboxEntity entity
                WHERE entity.recoveryEpoch = :recoveryEpoch AND entity.publishState = 'PENDING'
                  AND entity.destination = :destination AND entity.routingKey = :routingKey
                ORDER BY entity.nextPublishAt, entity.messageId
                """, Instant.class)
                .setParameter("recoveryEpoch", recoveryEpoch)
                .setParameter("destination", route.destination())
                .setParameter("routingKey", route.routingKey())
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    private static void requireLimit(int limit) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Outbox batch limit must be between 1 and 1000");
        }
    }

    private static OutboxRecord record(AsyncOutboxEntity entity) {
        return new OutboxRecord(new MessageEnvelope(entity.messageId(), entity.recoveryEpoch(),
                entity.kind(), entity.schemaVersion(), entity.producer(),
                entity.sourceType(), entity.sourceId(), entity.sourceVersion(), entity.eventOrTaskId(),
                entity.destination(), entity.routingKey(), entity.dispatchNo(), entity.payloadRef(),
                entity.correlationId(), entity.causationId()), entity.publishAttempts());
    }

    @Override
    public boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt) {
        return Boolean.TRUE.equals(transactions.execute(status -> entities.createQuery("""
                UPDATE AsyncOutboxEntity entity SET entity.publishState = 'CONFIRMED',
                    entity.confirmedAt = :confirmedAt, entity.lastErrorCode = NULL
                WHERE entity.messageId = :messageId AND entity.recoveryEpoch = :recoveryEpoch
                  AND entity.publishState = 'PENDING'
                """).setParameter("confirmedAt", confirmedAt).setParameter("messageId", messageId)
                .setParameter("recoveryEpoch", recoveryEpoch).executeUpdate() == 1));
    }

    @Override
    public boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode, Instant nextPublishAt) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            int updated = entities.createQuery("""
                    UPDATE AsyncOutboxEntity entity SET entity.publishAttempts = entity.publishAttempts + 1,
                        entity.nextPublishAt = :nextPublishAt, entity.lastErrorCode = :errorCode
                    WHERE entity.messageId = :messageId AND entity.recoveryEpoch = :recoveryEpoch
                      AND entity.publishState = 'PENDING'
                    """).setParameter("nextPublishAt", nextPublishAt).setParameter("errorCode", errorCode)
                    .setParameter("messageId", messageId).setParameter("recoveryEpoch", recoveryEpoch)
                    .executeUpdate();
            if (updated == 1) {
                notifications.outboxChanged();
            }
            return updated == 1;
        }));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OutboxStore.Dispatch> latestDispatch(UUID recoveryEpoch, OutboxRoute route,
            UUID eventOrTaskId) {
        List<Object[]> rows = entities.createQuery("""
                SELECT entity.dispatchNo, entity.payloadRef, entity.publishState, entity.confirmedAt
                FROM AsyncOutboxEntity entity
                WHERE entity.recoveryEpoch = :recoveryEpoch AND entity.destination = :destination
                  AND entity.routingKey = :routingKey AND entity.eventOrTaskId = :eventOrTaskId
                ORDER BY entity.dispatchNo DESC
                """, Object[].class)
                .setParameter("recoveryEpoch", recoveryEpoch)
                .setParameter("destination", route.destination())
                .setParameter("routingKey", route.routingKey())
                .setParameter("eventOrTaskId", eventOrTaskId)
                .setMaxResults(1)
                .getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = rows.getFirst();
        return Optional.of(new OutboxStore.Dispatch(((Number) row[0]).intValue(), (String) row[1],
                (String) row[2],
                (Instant) row[3]));
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox persistence requires the surrounding transaction");
        }
    }
}
