package io.github.iy88.project2.postgresql;

import java.util.Optional;
import java.util.UUID;

import io.github.iy88.project2.core.async.AsyncRuntimeState;
import io.github.iy88.project2.core.async.RuntimeStateStore;
import org.springframework.jdbc.core.JdbcTemplate;

public final class JdbcRuntimeStateStore implements RuntimeStateStore {

    private final JdbcTemplate jdbc;

    public JdbcRuntimeStateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<AsyncRuntimeState> current() {
        return jdbc.query("""
                SELECT gate_state, recovery_epoch, topology_version
                FROM public.async_runtime_state
                WHERE singleton
                """, (row, index) -> new AsyncRuntimeState(
                AsyncRuntimeState.GateState.valueOf(row.getString("gate_state")),
                row.getObject("recovery_epoch", UUID.class),
                row.getString("topology_version"))).stream().findFirst();
    }
}
