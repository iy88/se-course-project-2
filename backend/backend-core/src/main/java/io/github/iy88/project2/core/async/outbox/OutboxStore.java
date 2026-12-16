package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageIntent;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxStore {

    UUID persist(MessageIntent intent);

    List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now);

    List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now);

    /** Earliest pending publication time for one owned route, used to arm the delivery timer. */
    Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route);

    boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt);

    boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode, Instant nextPublishAt);
}
