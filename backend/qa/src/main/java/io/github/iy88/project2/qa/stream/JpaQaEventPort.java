package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Appends committed QA projection events inside the caller transaction and wakes after commit. */
public final class JpaQaEventPort implements QaPorts.QaEventPort {
    private static final Set<String> PERSISTED_EVENTS = Set.of(StreamEvents.PATH_CHANGED,
            StreamEvents.SOURCES, StreamEvents.DELTA, StreamEvents.COMPLETED, StreamEvents.FAILED,
            StreamEvents.QUERY_USAGE_UPDATED, StreamEvents.SESSION_DELETED);

    private final Supplier<QaPorts.QaMutationPort> mutation;
    private final StreamRepository repository;
    private final StreamPayloadCodec codec;
    private final AfterCommitStreamWake wake;
    private final Clock clock;

    public JpaQaEventPort(QaPorts.QaMutationPort mutation, StreamRepository repository,
            StreamPayloadCodec codec, AfterCommitStreamWake wake, Clock clock) {
        this(() -> Objects.requireNonNull(mutation, "mutation is required"), repository, codec, wake, clock);
    }

    public JpaQaEventPort(Supplier<QaPorts.QaMutationPort> mutation, StreamRepository repository,
            StreamPayloadCodec codec, AfterCommitStreamWake wake, Clock clock) {
        this.mutation = Objects.requireNonNull(mutation, "mutation is required");
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.codec = Objects.requireNonNull(codec, "codec is required");
        this.wake = Objects.requireNonNull(wake, "wake is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    @Override
    public long appendInTx(UUID sessionId, UUID answerVersionId, String eventType, Object payload) {
        if (sessionId == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "sessionId is required");
        }
        if (!PERSISTED_EVENTS.contains(eventType)) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "unsupported persisted stream event type");
        }
        if (payload == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "event payload is required");
        }
        String json = payload instanceof String text ? normalizedJson(text) : codec.write(payload);
        long seq = mutation.get().nextStreamSeqInTx(sessionId);
        if (seq < 1) {
            throw new IllegalStateException("stream sequence must be positive");
        }
        repository.addEvent(sessionId, seq, eventType, answerVersionId, json, Instant.now(clock));
        wake.schedule(sessionId, seq);
        return seq;
    }

    private String normalizedJson(String text) {
        try {
            codec.readTree(text);
            return text;
        } catch (IllegalArgumentException failure) {
            return codec.write(text);
        }
    }
}
