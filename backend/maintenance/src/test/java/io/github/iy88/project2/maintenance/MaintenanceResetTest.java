package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MaintenanceResetTest {

    @Test
    void requiresTheEnvironmentSpecificDestructiveConfirmation() {
        assertDoesNotThrow(() -> MaintenanceReset.requireConfirmation("dev", "RESET_DEV"));
        assertDoesNotThrow(() -> MaintenanceReset.requireConfirmation("prod", "RESET_PROD"));
        assertThrows(IllegalArgumentException.class,
                () -> MaintenanceReset.requireConfirmation("dev", "RESET_PROD"));
        assertThrows(IllegalArgumentException.class,
                () -> MaintenanceReset.requireConfirmation("prod", "RESET_DEV"));
    }
}
