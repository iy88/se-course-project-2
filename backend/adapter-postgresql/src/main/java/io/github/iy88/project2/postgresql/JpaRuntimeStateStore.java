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
        var state = entities.find(AsyncRuntimeStateEntity.class, Boolean.TRUE);
        return Optional.ofNullable(state).map(JpaRuntimeStateStore::view);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<AsyncRuntimeState> lockCurrent() {
        var state = entities.find(AsyncRuntimeStateEntity.class, Boolean.TRUE);
        if (state != null) {
            entities.refresh(state, LockModeType.PESSIMISTIC_READ);
        }
        return Optional.ofNullable(state).map(JpaRuntimeStateStore::view);
    }

    private static AsyncRuntimeState view(AsyncRuntimeStateEntity entity) {
        return new AsyncRuntimeState(entity.gateState(), entity.recoveryEpoch(), entity.topologyVersion());
    }
}
