package io.github.iy88.project2.maintenance.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    @Test
    void loadsTheConfiguredInvitationLifetime(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("environment");
        Files.writeString(file, """
                APP_ENV=dev
                DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/kejian
                DATABASE_USERNAME=project2
                DATABASE_PASSWORD=project2-secret
                ACCOUNT_INVITATION_TTL=PT36H
                """);

        assertEquals(Duration.ofHours(36), DatabaseSettings.load(file, Map.of()).invitationTtl());
    }

    @Test
    void rejectsInvalidInvitationLifetime(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("environment");
        Files.writeString(file, """
                APP_ENV=dev
                DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/kejian
                DATABASE_USERNAME=project2
                DATABASE_PASSWORD=project2-secret
                ACCOUNT_INVITATION_TTL=zero
                """);

        assertThrows(IllegalArgumentException.class, () -> DatabaseSettings.load(file, Map.of()));
    }

    @Test
    void requiresTheApplicationPasswordAtLoad(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("environment");
        Files.writeString(file, """
                APP_ENV=dev
                DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/kejian
                DATABASE_USERNAME=project2
                """);

        assertThrows(IllegalArgumentException.class, () -> DatabaseSettings.load(file, Map.of()));
    }

    private DatabaseSettings settings(String url, String environment) {
        return new DatabaseSettings(url, "project2", "secret", environment, null, null, null, Duration.ofDays(1));
    }
}
