package io.github.iy88.project2.core.async.runtime;

import java.util.Optional;

public interface RuntimeStateStore {

    Optional<AsyncRuntimeState> current();

    /**
     * Reads the runtime state while holding a row lock that blocks gate or epoch updates until the
     * surrounding transaction completes. Must be called inside a transaction.
     */
    Optional<AsyncRuntimeState> lockCurrent();
}
