package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

public final class AsyncRuntimeInitializer {

    private AsyncRuntimeInitializer() {}

    public static boolean initialize(DatabaseSettings settings) {
        return initialize(settings, settings.requiredTopologyVersion());
    }

    static boolean initialize(DatabaseSettings settings, String topologyVersion) {
        var jdbc = new JdbcTemplate(settings.dataSource());
        // A single insert preserves the existing epoch and gate on repeated or concurrent initialization.
        return jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, ?)
                ON CONFLICT (singleton) DO NOTHING
                """, UUID.randomUUID(), topologyVersion) == 1;
    }
}
