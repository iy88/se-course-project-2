package io.github.iy88.project2.core.recovery;

import java.time.Instant;
import java.util.UUID;

public record RecoveryChange(UUID operationId, Action action, UUID actor, UUID target,
        UUID child, long revision, Instant occurredAt) {
    public enum Action {
        DELETE_SESSION, DELETE_MESSAGE, TAKE_DOWN, DISABLE, ENABLE
    }
}
