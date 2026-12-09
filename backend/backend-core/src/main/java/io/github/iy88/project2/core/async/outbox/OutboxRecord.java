package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageEnvelope;

public record OutboxRecord(MessageEnvelope envelope, int publishAttempts) {

    public OutboxRecord {
        if (publishAttempts < 0) {
            throw new IllegalArgumentException("publishAttempts must not be negative");
        }
    }
}
