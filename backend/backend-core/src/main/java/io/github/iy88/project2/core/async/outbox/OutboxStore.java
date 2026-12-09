package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageIntent;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxStore {

    UUID persist(MessageIntent intent);

    List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now);

    List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now);

    boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt);

    boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode, Instant nextPublishAt);
}
