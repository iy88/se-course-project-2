package io.github.iy88.project2.qa.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** PostgreSQL-backed bounded stream reader with explicit gap detection. */
public final class JpaStreamReader implements StreamReader {
    private final StreamRepository repository;
    private final int maxLimit;

    public JpaStreamReader(StreamRepository repository, int maxLimit) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        if (maxLimit < 1) {
            throw new IllegalArgumentException("maxLimit must be positive");
        }
        this.maxLimit = maxLimit;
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
            events.add(new StreamEvent(row.seq(), row.eventType(), row.answerVersionId(),
                    row.payload(), row.createdAt()));
            expected++;
        }
        return Result.of(events);
    }
}
