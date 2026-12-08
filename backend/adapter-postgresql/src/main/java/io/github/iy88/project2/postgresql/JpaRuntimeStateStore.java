package io.github.iy88.project2.postgresql;

import java.util.Optional;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import jakarta.persistence.EntityManager;

public class JpaRuntimeStateStore implements RuntimeStateStore {

    private final EntityManager entities;

    public JpaRuntimeStateStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public Optional<AsyncRuntimeState> current() {
        var state = entities.find(AsyncRuntimeStateEntity.class, Boolean.TRUE);
        return Optional.ofNullable(state).map(entity -> new AsyncRuntimeState(entity.gateState(),
                entity.recoveryEpoch(), entity.topologyVersion()));
    }
}
