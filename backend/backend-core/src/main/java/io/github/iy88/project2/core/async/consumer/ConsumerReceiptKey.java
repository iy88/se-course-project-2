package io.github.iy88.project2.core.async.consumer;

import java.util.Objects;
import java.util.UUID;

public record ConsumerReceiptKey(UUID eventOrTaskId, String consumerName, String scopeKey) {

    public ConsumerReceiptKey {
        Objects.requireNonNull(eventOrTaskId, "eventOrTaskId");
        if (consumerName == null || consumerName.isBlank()) {
            throw new IllegalArgumentException("consumerName must not be blank");
        }
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("scopeKey must not be blank");
        }
    }
}
