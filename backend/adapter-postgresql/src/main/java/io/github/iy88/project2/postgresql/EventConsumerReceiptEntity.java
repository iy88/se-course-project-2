package io.github.iy88.project2.postgresql;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "event_consumer_receipt", schema = "public")
public class EventConsumerReceiptEntity {
    @EmbeddedId
    private EventConsumerReceiptKey id;

    @Column(name = "receipt_state")
    private String receiptState;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected EventConsumerReceiptEntity() {
    }
}
