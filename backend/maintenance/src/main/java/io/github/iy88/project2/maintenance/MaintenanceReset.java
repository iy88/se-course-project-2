package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;

import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;

final class MaintenanceReset {

    private MaintenanceReset() {}

    static String run(Path file, Map<String, String> environment, String confirmation)
            throws IOException, SQLException {
        var database = DatabaseSettings.load(file, environment);
        requireConfirmation(database.environment(), confirmation);
        var messaging = MessagingSettings.load(file, environment);
        var redisSettings = ResetSettings.load(file, environment);
        if (!database.environment().equals(redisSettings.environment())) {
            throw new IllegalArgumentException("APP_ENV settings disagree across the environment file");
        }

        try {
            new RabbitMqProvisioner(messaging).resetAndProvision();
            MessagingProbe.verify(messaging);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("RabbitMQ reset was interrupted", exception);
        } catch (java.util.concurrent.TimeoutException exception) {
            throw new IllegalStateException("RabbitMQ reset verification timed out", exception);
        }

        int applied = new PostgresMaintenance(database).resetData();
        boolean seeded = Maintenance.seedAsyncState(database);
        long deleted = clearRedis(redisSettings);
        return "Reset " + database.environment() + " components: PostgreSQL migrations=" + applied
                + ", async runtime state " + (seeded ? "initialized" : "preserved")
                + "; RabbitMQ vhost/accounts recreated; Redis keys deleted=" + deleted;
    }

    static void requireConfirmation(String environment, String confirmation) {
        String expected = "RESET_" + environment.toUpperCase(java.util.Locale.ROOT);
        if (!expected.equals(confirmation)) {
            throw new IllegalArgumentException("reset for " + environment + " requires --confirm=" + expected);
        }
    }

    private static long clearRedis(ResetSettings settings) {
        var client = RedisClient.create(settings.redisUrl());
        try (var connection = client.connect()) {
            return new RedisStringCache(connection.sync(), settings.redisNamespace()).clearNamespace();
        } finally {
            client.shutdown();
        }
    }
}
