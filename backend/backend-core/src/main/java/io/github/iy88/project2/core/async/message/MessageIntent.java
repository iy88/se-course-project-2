package io.github.iy88.project2.core.async.message;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record MessageIntent(MessageEnvelope envelope, String dedupeDigest, Instant availableAt) {

    public MessageIntent {
        Objects.requireNonNull(envelope, "envelope");
        if (dedupeDigest == null || dedupeDigest.isBlank()) {
            throw new IllegalArgumentException("dedupeDigest must not be blank");
        }
        Objects.requireNonNull(availableAt, "availableAt");
    }

    public UUID messageId() {
        return envelope.messageId();
    }
}
