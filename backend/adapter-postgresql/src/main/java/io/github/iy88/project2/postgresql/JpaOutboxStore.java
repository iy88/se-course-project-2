package io.github.iy88.project2.postgresql;

import java.sql.Timestamp;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import jakarta.persistence.EntityManager;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final @Nullable OutboxOwnership ownership;

    public JpaOutboxStore(EntityManager entities, PostgresOutboxNotification notifications,
            PlatformTransactionManager transactionManager) {
        this(entities, notifications, transactionManager, null);
    }

    @Autowired
    public JpaOutboxStore(EntityManager entities, PostgresOutboxNotification notifications,
            PlatformTransactionManager transactionManager, @Nullable OutboxOwnership ownership) {
        this.entities = entities;
        this.notifications = notifications;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ownership = ownership;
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
        if (ownership != null) {
            return ownership.inOwnedTransaction(connection ->
                    selectDue(connection, recoveryEpoch, null, limit, now));
        }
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
        if (ownership != null) {
            return ownership.inOwnedTransaction(connection ->
                    selectDue(connection, recoveryEpoch, route, limit, now));
        }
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
        if (ownership != null) {
            return ownership.inOwnedTransaction(connection ->
                    selectNextPendingAt(connection, recoveryEpoch, route));
        }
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

    @Override
    @Transactional(readOnly = true)
    public Map<OutboxRoute, Instant> pendingHeads(UUID recoveryEpoch, List<OutboxRoute> routes) {
        if (ownership == null) {
            return OutboxStore.super.pendingHeads(recoveryEpoch, routes);
        }
        // One bounded index probe per registered pair. Do not let unowned rows arm the timer.
        return ownership.inOwnedTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT r.destination, r.routing_key, head.next_publish_at
                    FROM unnest(?::text[], ?::text[]) AS r(destination, routing_key)
                    CROSS JOIN LATERAL (
                        SELECT next_publish_at FROM public.async_outbox o
                        WHERE o.recovery_epoch = ? AND o.publish_state = 'PENDING'
                          AND o.destination = r.destination AND o.routing_key = r.routing_key
                        ORDER BY o.next_publish_at, o.message_id LIMIT 1
                    ) head
                    """)) {
                statement.setObject(1, routes.stream().map(OutboxRoute::destination).toArray(String[]::new));
                statement.setObject(2, routes.stream().map(OutboxRoute::routingKey).toArray(String[]::new));
                statement.setObject(3, recoveryEpoch);
                Map<OutboxRoute, Instant> heads = new LinkedHashMap<>();
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        heads.put(new OutboxRoute(result.getString(1), result.getString(2)),
                                result.getObject(3, OffsetDateTime.class).toInstant());
                    }
                }
                return heads;
            }
        });
    }

    @Override
    public int confirmBatch(List<UUID> messageIds, UUID recoveryEpoch, Instant confirmedAt) {
        if (ownership == null) {
            return OutboxStore.super.confirmBatch(messageIds, recoveryEpoch, confirmedAt);
        }
        return ownership.inOwnedTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE public.async_outbox
                    SET publish_state = 'CONFIRMED', confirmed_at = ?, last_error_code = NULL
                    WHERE message_id = ANY(?::uuid[]) AND recovery_epoch = ? AND publish_state = 'PENDING'
                    """)) {
                statement.setObject(1, OffsetDateTime.ofInstant(confirmedAt, ZoneOffset.UTC));
                statement.setArray(2, connection.createArrayOf("uuid", messageIds.toArray()));
                statement.setObject(3, recoveryEpoch);
                return statement.executeUpdate();
            }
        });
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
        if (ownership != null) {
            try {
                return Boolean.TRUE.equals(ownership.inOwnedTransaction(connection ->
                        updateConfirmed(connection, messageId, recoveryEpoch, confirmedAt)));
            } catch (OutboxOwnership.OwnershipLostException lost) {
                return false;
            }
        }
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
        if (ownership != null) {
            try {
                return Boolean.TRUE.equals(ownership.inOwnedTransaction(connection ->
                        updateFailure(connection, messageId, recoveryEpoch, errorCode, nextPublishAt)));
            } catch (OutboxOwnership.OwnershipLostException lost) {
                return false;
            }
        }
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

    private static List<OutboxRecord> selectDue(Connection connection, UUID recoveryEpoch, OutboxRoute route,
            int limit, Instant now) throws SQLException {
        boolean filtered = route != null;
        String sql = """
                SELECT message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                       source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                       correlation_id, causation_id, publish_attempts
                FROM public.async_outbox
                WHERE recovery_epoch = ? AND publish_state = 'PENDING'
                  AND next_publish_at <= ?
                """ + (filtered ? "  AND destination = ? AND routing_key = ?\n" : "")
                + "ORDER BY next_publish_at, message_id LIMIT ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            statement.setObject(index++, recoveryEpoch);
            statement.setObject(index++, OffsetDateTime.ofInstant(now, ZoneOffset.UTC));
            if (filtered) {
                statement.setString(index++, route.destination());
                statement.setString(index++, route.routingKey());
            }
            statement.setInt(index, limit);
            try (ResultSet rows = statement.executeQuery()) {
                List<OutboxRecord> records = new ArrayList<>();
                while (rows.next()) {
                    records.add(record(rows));
                }
                return records;
            }
        }
    }

    private static Optional<Instant> selectNextPendingAt(Connection connection, UUID recoveryEpoch,
            OutboxRoute route) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT next_publish_at
                FROM public.async_outbox
                WHERE recovery_epoch = ? AND publish_state = 'PENDING'
                  AND destination = ? AND routing_key = ?
                ORDER BY next_publish_at, message_id LIMIT 1
                """)) {
            statement.setObject(1, recoveryEpoch);
            statement.setString(2, route.destination());
            statement.setString(3, route.routingKey());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                return Optional.ofNullable(rows.getObject(1, OffsetDateTime.class)).map(OffsetDateTime::toInstant);
            }
        }
    }

    private static boolean updateConfirmed(Connection connection, UUID messageId, UUID recoveryEpoch,
            Instant confirmedAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE public.async_outbox
                SET publish_state = 'CONFIRMED', confirmed_at = ?, last_error_code = NULL
                WHERE message_id = ? AND recovery_epoch = ? AND publish_state = 'PENDING'
                """)) {
            statement.setObject(1, OffsetDateTime.ofInstant(confirmedAt, ZoneOffset.UTC));
            statement.setObject(2, messageId);
            statement.setObject(3, recoveryEpoch);
            return statement.executeUpdate() == 1;
        }
    }

    private static boolean updateFailure(Connection connection, UUID messageId, UUID recoveryEpoch,
            String errorCode, Instant nextPublishAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE public.async_outbox
                SET publish_attempts = publish_attempts + 1, next_publish_at = ?, last_error_code = ?
                WHERE message_id = ? AND recovery_epoch = ? AND publish_state = 'PENDING'
                """)) {
            statement.setObject(1, OffsetDateTime.ofInstant(nextPublishAt, ZoneOffset.UTC));
            statement.setString(2, errorCode);
            statement.setObject(3, messageId);
            statement.setObject(4, recoveryEpoch);
            int updated = statement.executeUpdate();
            if (updated == 1) {
                try (PreparedStatement notify = connection.prepareStatement("SELECT pg_notify(?, '')")) {
                    notify.setString(1, PostgresNotificationChannels.OUTBOX);
                    notify.execute();
                }
            }
            return updated == 1;
        }
    }

    private static OutboxRecord record(ResultSet row) throws SQLException {
        MessageEnvelope envelope = new MessageEnvelope(
                row.getObject("message_id", UUID.class),
                row.getObject("recovery_epoch", UUID.class),
                MessageKind.valueOf(row.getString("kind")),
                row.getString("schema_version"),
                row.getString("producer"),
                row.getString("source_type"),
                row.getObject("source_id", UUID.class),
                row.getLong("source_version"),
                row.getObject("event_or_task_id", UUID.class),
                row.getString("destination"),
                row.getString("routing_key"),
                row.getInt("dispatch_no"),
                row.getString("payload_ref"),
                row.getObject("correlation_id", UUID.class),
                row.getObject("causation_id", UUID.class));
        return new OutboxRecord(envelope, row.getInt("publish_attempts"));
    }
}
