package io.github.iy88.project2.core.async.runtime;

import java.util.Objects;
import java.util.UUID;

public record AsyncRuntimeState(GateState gateState, UUID recoveryEpoch, String topologyVersion) {

    public enum GateState {
        OPEN,
        FENCED
    }

    public AsyncRuntimeState {
        Objects.requireNonNull(gateState, "gateState");
        Objects.requireNonNull(recoveryEpoch, "recoveryEpoch");
        if (topologyVersion == null || topologyVersion.isBlank()) {
            throw new IllegalArgumentException("topologyVersion must not be blank");
        }
    }
}
