package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageIntent;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxStore {

    /** Latest persisted dispatch for one task identity on a route in the current recovery epoch. */
    record Dispatch(int dispatchNo, String payloadRef, String publishState, Instant confirmedAt) { }

    UUID persist(MessageIntent intent);

    List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now);

    List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now);

    /** Earliest pending publication time for one owned route, used to arm the delivery timer. */
    Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route);

    boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt);

    boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode, Instant nextPublishAt);

    /**
     * Reads the latest attempt to publish one task so recovery can inspect durable progress before
     * creating another dispatch number.
     */
    default Optional<Dispatch> latestDispatch(UUID recoveryEpoch, OutboxRoute route, UUID eventOrTaskId) {
        return Optional.empty();
    }
}
