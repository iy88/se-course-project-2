package io.github.iy88.project2.notification;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Read-only JPA projection of a notification intent; array recipients use explicit native SQL. */
@Entity
@Table(name = "notification_outbox", schema = "public")
class NotificationOutboxEntity {
    @Id
    private UUID id;

    @Column(name = "subject_type")
    private String subjectType;

    @Column(name = "subject_id")
    private UUID subjectId;

    @Column(name = "event_key")
    private String eventKey;

    @Column(name = "event_type")
    private String eventType;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    @Column(name = "transfer_id")
    private UUID transferId;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "delivery_state")
    private String deliveryState;

    @Column(name = "dispatch_no")
    private int dispatchNo;

    @Column(name = "attempt_count")
    private int attemptCount;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "last_error_code")
    private String lastErrorCode;

    protected NotificationOutboxEntity() {
    }

    UUID id() {
        return id;
    }

    String subjectType() {
        return subjectType;
    }

    UUID subjectId() {
        return subjectId;
    }

    String eventKey() {
        return eventKey;
    }

    String eventType() {
        return eventType;
    }

    Instant occurredAt() {
        return occurredAt;
    }

    UUID transferId() {
        return transferId;
    }

    Instant createdAt() {
        return createdAt;
    }

    String deliveryState() {
        return deliveryState;
    }

    int dispatchNo() {
        return dispatchNo;
    }

    int attemptCount() {
        return attemptCount;
    }

    Instant deliveredAt() {
        return deliveredAt;
    }

    String lastErrorCode() {
        return lastErrorCode;
    }
}
