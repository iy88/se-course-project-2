package io.github.iy88.project2.core.async.runtime;

import java.util.Objects;
import java.util.UUID;

/** Local worker hint for the recovery epoch carried by the broker delivery. */
public record RecoveryRequested(UUID recoveryEpoch) {
    public RecoveryRequested {
        Objects.requireNonNull(recoveryEpoch, "recoveryEpoch");
    }
}
