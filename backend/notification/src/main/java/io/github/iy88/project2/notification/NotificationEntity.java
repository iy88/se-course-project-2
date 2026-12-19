package io.github.iy88.project2.notification;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One recipient's immutable source projection and read timestamp. */
@Entity
@Table(name = "notification", schema = "public")
class NotificationEntity {
    @Id
    private UUID id;

    @Column(name = "outbox_id")
    private UUID outboxId;

    @Column(name = "recipient_id")
    private UUID recipientId;

    @Column(name = "summary")
    private String summary;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "read_at")
    private Instant readAt;

    protected NotificationEntity() {
    }

    UUID id() {
        return id;
    }

    UUID outboxId() {
        return outboxId;
    }

    UUID recipientId() {
        return recipientId;
    }

    String summary() {
        return summary;
    }

    Instant createdAt() {
        return createdAt;
    }

    Instant readAt() {
        return readAt;
    }
}
