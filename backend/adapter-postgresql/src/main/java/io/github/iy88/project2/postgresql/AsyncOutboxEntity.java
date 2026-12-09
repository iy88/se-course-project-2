package io.github.iy88.project2.postgresql;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import io.github.iy88.project2.core.async.message.MessageKind;

@Entity
@Table(name = "async_outbox", schema = "public")
public class AsyncOutboxEntity {
    @Id
    @Column(name = "message_id")
    private UUID messageId;

    @Column(name = "recovery_epoch")
    private UUID recoveryEpoch;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind")
    private MessageKind kind;

    @Column(name = "schema_version")
    private String schemaVersion;

    @Column(name = "producer")
    private String producer;

    @Column(name = "source_type")
    private String sourceType;

    @Column(name = "source_id")
    private UUID sourceId;

    @Column(name = "source_version")
    private long sourceVersion;

    @Column(name = "event_or_task_id")
    private UUID eventOrTaskId;

    @Column(name = "destination")
    private String destination;

    @Column(name = "routing_key")
    private String routingKey;

    @Column(name = "dispatch_no")
    private int dispatchNo;

    @Column(name = "payload_ref")
    private String payloadRef;

    @Column(name = "dedupe_digest")
    private String dedupeDigest;

    @Column(name = "correlation_id")
    private UUID correlationId;

    @Column(name = "causation_id")
    private UUID causationId;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "available_at")
    private Instant availableAt;

    @Column(name = "publish_state")
    private String publishState;

    @Column(name = "publish_attempts")
    private int publishAttempts;

    @Column(name = "next_publish_at")
    private Instant nextPublishAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "last_error_code")
    private String lastErrorCode;

    protected AsyncOutboxEntity() {
    }

    public UUID messageId() {
        return messageId;
    }

    public UUID recoveryEpoch() {
        return recoveryEpoch;
    }

    public MessageKind kind() {
        return kind;
    }

    public String schemaVersion() {
        return schemaVersion;
    }

    public String producer() {
        return producer;
    }

    public String sourceType() {
        return sourceType;
    }

    public UUID sourceId() {
        return sourceId;
    }

    public long sourceVersion() {
        return sourceVersion;
    }

    public UUID eventOrTaskId() {
        return eventOrTaskId;
    }

    public String destination() {
        return destination;
    }

    public String routingKey() {
        return routingKey;
    }

    public int dispatchNo() {
        return dispatchNo;
    }

    public String payloadRef() {
        return payloadRef;
    }

    public String dedupeDigest() {
        return dedupeDigest;
    }

    public UUID correlationId() {
        return correlationId;
    }

    public UUID causationId() {
        return causationId;
    }

    public int publishAttempts() {
        return publishAttempts;
    }
}
