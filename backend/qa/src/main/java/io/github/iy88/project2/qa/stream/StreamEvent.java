package io.github.iy88.project2.qa.stream;

import java.time.Instant;
import java.util.UUID;

/** One committed session stream event read from PostgreSQL. */
public record StreamEvent(long seq, String eventType, UUID answerVersionId, String data,
        Instant createdAt) {
    public StreamEvent {
        if (seq <= 0) {
            throw new IllegalArgumentException("stream seq must be positive");
        }
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("event type is required");
        }
        if (data == null || data.isBlank()) {
            throw new IllegalArgumentException("event payload is required");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("createdAt is required");
        }
    }

    public String sseId() {
        return Long.toString(seq);
    }
}
