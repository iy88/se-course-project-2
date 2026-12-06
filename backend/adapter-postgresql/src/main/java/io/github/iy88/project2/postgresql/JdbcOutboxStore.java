package io.github.iy88.project2.postgresql;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageIntent;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxRecord;
import io.github.iy88.project2.core.async.OutboxStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public final class JdbcOutboxStore implements OutboxStore {

    private static final String UNIQUE_KEY = """
            recovery_epoch = ? AND kind = ? AND event_or_task_id = ?
            AND destination = ? AND dispatch_no = ?
            """;

    private final JdbcTemplate jdbc;

    public JdbcOutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID persist(MessageIntent intent) {
        MessageEnvelope envelope = intent.envelope();
        UUID messageId = envelope.messageId();
        int inserted = jdbc.update("""
                INSERT INTO public.async_outbox (
                    message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                    source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                    dedupe_digest, correlation_id, causation_id, available_at, publish_state,
                    publish_attempts, next_publish_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, ?)
                ON CONFLICT (recovery_epoch, kind, event_or_task_id, destination, dispatch_no) DO NOTHING
                """, messageId, envelope.recoveryEpoch(), envelope.kind().name(), envelope.schemaVersion(),
                envelope.producer(), envelope.sourceType(), envelope.sourceId(), envelope.sourceVersion(),
                envelope.eventOrTaskId(), envelope.destination(), envelope.routingKey(), envelope.dispatchNo(),
                envelope.payloadRef(), intent.dedupeDigest(), envelope.correlationId(), envelope.causationId(),
                Timestamp.from(intent.availableAt()), Timestamp.from(intent.availableAt()));
        if (inserted == 1) {
            jdbc.query("SELECT pg_notify('project2_outbox', '')", row -> null);
            return messageId;
        }

        String existingDigest = jdbc.queryForObject("SELECT dedupe_digest FROM public.async_outbox WHERE "
                + UNIQUE_KEY, String.class,
                envelope.recoveryEpoch(), envelope.kind().name(), envelope.eventOrTaskId(),
                envelope.destination(), envelope.dispatchNo());
        if (!intent.dedupeDigest().equals(existingDigest)) {
            throw new IllegalStateException("Outbox unique key was reused with a different digest");
        }
        return jdbc.queryForObject("SELECT message_id FROM public.async_outbox WHERE " + UNIQUE_KEY,
                UUID.class,
                envelope.recoveryEpoch(), envelope.kind().name(), envelope.eventOrTaskId(),
                envelope.destination(), envelope.dispatchNo());
    }

    @Override
    public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Outbox batch limit must be between 1 and 1000");
        }
        return jdbc.query("""
                SELECT message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                       source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                       correlation_id, causation_id, publish_attempts
                FROM public.async_outbox
                WHERE recovery_epoch = ? AND publish_state = 'PENDING' AND next_publish_at <= ?
                ORDER BY next_publish_at, message_id
                LIMIT ?
                """, (row, index) -> new OutboxRecord(new MessageEnvelope(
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
                row.getObject("causation_id", UUID.class)),
                row.getInt("publish_attempts")), recoveryEpoch, Timestamp.from(now), limit);
    }

    @Override
    public boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt) {
        return jdbc.update("""
                UPDATE public.async_outbox
                SET publish_state = 'CONFIRMED', confirmed_at = ?, last_error_code = NULL
                WHERE message_id = ? AND recovery_epoch = ? AND publish_state = 'PENDING'
                """, Timestamp.from(confirmedAt), messageId, recoveryEpoch) == 1;
    }

    @Override
    public boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode, Instant nextPublishAt) {
        return jdbc.update("""
                UPDATE public.async_outbox
                SET publish_attempts = publish_attempts + 1, next_publish_at = ?, last_error_code = ?
                WHERE message_id = ? AND recovery_epoch = ? AND publish_state = 'PENDING'
                """, Timestamp.from(nextPublishAt), errorCode, messageId, recoveryEpoch) == 1;
    }
}
