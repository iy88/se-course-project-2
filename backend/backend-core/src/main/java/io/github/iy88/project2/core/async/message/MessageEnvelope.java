package io.github.iy88.project2.core.async.message;

import java.util.Objects;
import java.util.UUID;

public record MessageEnvelope(
        UUID messageId,
        UUID recoveryEpoch,
        MessageKind kind,
        String schemaVersion,
        String producer,
        String sourceType,
        UUID sourceId,
        long sourceVersion,
        UUID eventOrTaskId,
        String destination,
        String routingKey,
        int dispatchNo,
        String payloadRef,
        UUID correlationId,
        UUID causationId) {

    public MessageEnvelope {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(recoveryEpoch, "recoveryEpoch");
        Objects.requireNonNull(kind, "kind");
        requireText(schemaVersion, "schemaVersion");
        requireText(producer, "producer");
        requireText(sourceType, "sourceType");
        Objects.requireNonNull(sourceId, "sourceId");
        if (sourceVersion < 0) {
            throw new IllegalArgumentException("sourceVersion must not be negative");
        }
        Objects.requireNonNull(eventOrTaskId, "eventOrTaskId");
        requireText(destination, "destination");
        requireText(routingKey, "routingKey");
        if (dispatchNo < 1) {
            throw new IllegalArgumentException("dispatchNo must be positive");
        }
        requireText(payloadRef, "payloadRef");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
