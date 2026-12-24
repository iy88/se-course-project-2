package io.github.iy88.project2.core.recovery;

import java.time.Instant;
import java.util.UUID;

public record RecoveryChange(UUID operationId, Action action, UUID actor, UUID target,
        UUID child, long revision, Instant occurredAt, Decision decision) {
    public RecoveryChange(UUID operationId, Action action, UUID actor, UUID target, UUID child,
            long revision, Instant occurredAt) {
        this(operationId, action, actor, target, child, revision, occurredAt, null);
    }

    public record Decision(UUID requestId, String reviewerRole, String reason, String fingerprint, UUID candidate) {}


    public enum Action {
        DELETE_SESSION, DELETE_MESSAGE, TAKE_DOWN, DISABLE, ENABLE
    }
}
