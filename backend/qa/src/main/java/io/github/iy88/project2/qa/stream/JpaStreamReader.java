package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** PostgreSQL-backed bounded stream reader with explicit gap detection. */
public final class JpaStreamReader implements StreamReader {
    private final StreamRepository repository;
    private final int maxLimit;
    private final StreamPayloadCodec codec;

    public JpaStreamReader(StreamRepository repository, int maxLimit) {
        this(repository, maxLimit, new StreamPayloadCodec());
    }

    public JpaStreamReader(StreamRepository repository, int maxLimit, StreamPayloadCodec codec) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        if (maxLimit < 1) {
            throw new IllegalArgumentException("maxLimit must be positive");
        }
        this.maxLimit = maxLimit;
        this.codec = Objects.requireNonNull(codec, "codec is required");
    }

    @Override
    public Result readAfter(UUID sessionId, long afterSeq, int limit, long deleteRevision) {
        if (sessionId == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "sessionId is required");
        }
        if (afterSeq < 0 || deleteRevision < 0) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "stream watermarks must not be negative");
        }
        if (limit < 1) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "limit must be positive");
        }
        List<StreamEventEntity> rows = repository.readAfterEntities(sessionId, afterSeq,
                Math.min(limit, maxLimit));
        if (rows.isEmpty()) {
            return Result.of(List.of());
        }
        List<StreamEvent> events = new ArrayList<>(rows.size());
        long expected = afterSeq + 1;
        for (StreamEventEntity row : rows) {
            if (row.seq() != expected) {
                return Result.gapFound();
            }
            if (isInvalidDelta(row)) {
                // Non-contract payloads are never replayed; resnapshot instead.
                return Result.gapFound();
            }
            events.add(new StreamEvent(row.seq(), row.eventType(), row.answerVersionId(),
                    row.payload(), row.createdAt()));
            expected++;
        }
        return Result.of(events);
    }

    private boolean isInvalidDelta(StreamEventEntity row) {
        if (!StreamEvents.DELTA.equals(row.eventType())) {
            return false;
        }
        try {
            JsonNode payload = codec.readTree(row.payload());
            if (payload == null || !payload.isObject()) {
                return true;
            }
            JsonNode answer = payload.get("answerVersionId");
            JsonNode channel = payload.get("channel");
            JsonNode text = payload.get("textAppend");
            if (answer == null || !answer.isTextual() || row.answerVersionId() == null
                    || !row.answerVersionId().toString().equals(answer.asText())) {
                return true;
            }
            if (channel == null || !channel.isTextual() || text == null || !text.isTextual()) {
                return true;
            }
            String value = channel.asText();
            return !StreamEvents.CHANNEL_CONTENT.equals(value)
                    && !StreamEvents.CHANNEL_THINKING.equals(value);
        } catch (RuntimeException failure) {
            return true;
        }
    }
}
