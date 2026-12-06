package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MaintenanceResetTest {

    @Test
    void requiresLocalDevelopmentConfirmation() {
        assertDoesNotThrow(() -> MaintenanceReset.requireConfirmation("dev", "RESET_DEV"));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.requireConfirmation("dev", "RESET_PROD"));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.requireConfirmation("prod", "RESET_PROD"));
    }

    @ParameterizedTest
    @EnumSource(Dependency.class)
    void preflightFailureStopsBeforeAnyMutation(Dependency failed) throws Exception {
        var postgres = mock(PostgresMaintenance.class);
        var rabbit = mock(RabbitMqProvisioner.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> redis = mock(RedisCommands.class);
        var failure = new IllegalStateException("Preflight failed");
        switch (failed) {
            case POSTGRES -> doThrow(failure).when(postgres).checkResetTarget();
            case RABBITMQ -> doThrow(failure).when(rabbit).checkResetTarget();
            case REDIS -> when(redis.ping()).thenThrow(failure);
        }

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> MaintenanceReset.reset(null, null, "test", postgres, rabbit, redis)));

        verify(postgres).checkResetTarget();
        if (failed != Dependency.POSTGRES) {
            verify(rabbit).checkResetTarget();
        }
        if (failed == Dependency.REDIS) {
            verify(redis).ping();
        }
        verifyNoMoreInteractions(postgres, rabbit, redis);
    }

    private enum Dependency {
        POSTGRES, RABBITMQ, REDIS
    }
}
