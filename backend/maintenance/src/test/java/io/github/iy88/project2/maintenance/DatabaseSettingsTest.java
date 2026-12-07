package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class DatabaseSettingsTest {

    @Test
    void developmentOperationsRequireAnExplicitLocalDevelopmentDatabase() {
        String local = "jdbc:postgresql://127.0.0.1:5432/course_sandbox";
        assertDoesNotThrow(() -> settings(local, "dev").requireLocalDevelopmentDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local, "prod").requireLocalDevelopmentDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local + "?service=prod", "dev")
                .requireLocalDevelopmentDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local.replace("127.0.0.1", "db"), "dev")
                .requireLocalDevelopmentDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local.replace("/course_sandbox", "/"), "dev")
                .requireLocalDevelopmentDatabase());
    }

    private DatabaseSettings settings(String url, String environment) {
        return new DatabaseSettings(url, "project2", null, environment, null, null, null);
    }
}
