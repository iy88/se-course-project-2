package io.github.iy88.project2.postgresql;

import java.util.Optional;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public class JpaRuntimeStateStore implements RuntimeStateStore {

    private final EntityManager entities;

    public JpaRuntimeStateStore(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public Optional<AsyncRuntimeState> current() {
        return state(entities.find(AsyncRuntimeStateEntity.class, Boolean.TRUE));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<AsyncRuntimeState> lockCurrent() {
        return state(entities.find(AsyncRuntimeStateEntity.class, Boolean.TRUE, LockModeType.PESSIMISTIC_WRITE));
    }

    private static Optional<AsyncRuntimeState> state(AsyncRuntimeStateEntity entity) {
        return Optional.ofNullable(entity).map(value -> new AsyncRuntimeState(value.gateState(),
                value.recoveryEpoch(), value.topologyVersion()));
    }
}
