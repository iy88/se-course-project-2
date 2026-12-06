package io.github.iy88.project2.core.async;

import java.util.Optional;

public interface RuntimeStateStore {

    Optional<AsyncRuntimeState> current();
}
