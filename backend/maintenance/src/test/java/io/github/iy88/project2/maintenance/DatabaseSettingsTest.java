package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class DatabaseSettingsTest {

    @Test
    void seedRequiresAnExplicitLocalDevelopmentOrTestDatabase() {
        String local = "jdbc:postgresql://127.0.0.1:5432/course_sandbox";
        assertDoesNotThrow(() -> settings(local, "test").requireLocalFixtureDatabase());
        assertDoesNotThrow(() -> settings(local, "dev").requireLocalFixtureDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local, "prod").requireLocalFixtureDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local + "?service=prod", "test")
                .requireLocalFixtureDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local.replace("127.0.0.1", "db"), "test")
                .requireLocalFixtureDatabase());
        assertThrows(IllegalArgumentException.class, () -> settings(local.replace("/course_sandbox", "/"), "test")
                .requireLocalFixtureDatabase());
    }

    private DatabaseSettings settings(String url, String environment) {
        return new DatabaseSettings(url, "project2", "", environment);
    }
}
