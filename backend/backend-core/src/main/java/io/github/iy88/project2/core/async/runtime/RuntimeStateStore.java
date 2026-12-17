package io.github.iy88.project2.core.async.runtime;

import java.util.Optional;

public interface RuntimeStateStore {

    Optional<AsyncRuntimeState> current();

    /**
     * Reads the runtime singleton while locking its row for the current transaction. Callers use this
     * before a switch that must not commit after a recovery gate change.
     */
    Optional<AsyncRuntimeState> lockCurrent();
}
