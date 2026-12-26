package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageIntent;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    /** One head per nonempty registered route, including future timers. */
    default Map<OutboxRoute, Instant> pendingHeads(UUID recoveryEpoch, List<OutboxRoute> routes) {
        Map<OutboxRoute, Instant> heads = new LinkedHashMap<>();
        for (OutboxRoute route : routes) {
            nextPendingAt(recoveryEpoch, route).ifPresent(at -> heads.put(route, at));
        }
        return heads;
    }

    default int confirmBatch(List<UUID> messageIds, UUID recoveryEpoch, Instant confirmedAt) {
        int updated = 0;
        for (UUID id : messageIds) {
            if (recordConfirmed(id, recoveryEpoch, confirmedAt)) {
                updated++;
            }
        }
        return updated;
    }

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
