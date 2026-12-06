package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.sync.RedisCommands;

final class MaintenanceReset {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]");

    private MaintenanceReset() {}

    static String run(Path file, Map<String, String> environment, String confirmation)
            throws IOException, SQLException {
        var database = DatabaseSettings.load(file, environment);
        requireConfirmation(database.environment(), confirmation);
        var messaging = MessagingSettings.load(file, environment);
        var redisSettings = ResetSettings.load(file, environment);
        database.requiredTopologyVersion();
        database.requireLocalFixtureDatabase();
        requireLocalTargets(messaging, URI.create(redisSettings.redisUrl()));

        var postgres = new PostgresMaintenance(database);
        var rabbit = new RabbitMqProvisioner(messaging);
        var redisClient = RedisClient.create(redisSettings.redisUrl());
        try (var connection = redisClient.connect()) {
            var redis = connection.sync();
            return reset(database, messaging, redisSettings.redisNamespace(), postgres, rabbit, redis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("RabbitMQ reset was interrupted", exception);
        } catch (TimeoutException exception) {
            throw new IllegalStateException("RabbitMQ reset verification timed out", exception);
        } finally {
            redisClient.shutdown();
        }
    }

    static String reset(DatabaseSettings database, MessagingSettings messaging, String namespace,
            PostgresMaintenance postgres, RabbitMqProvisioner rabbit, RedisCommands<String, String> redis)
            throws SQLException, IOException, InterruptedException, TimeoutException {
        postgres.checkResetTarget();
        rabbit.checkResetTarget();
        if (!"PONG".equals(redis.ping())) {
            throw new IllegalStateException("Redis reset target did not respond to PING");
        }

        int applied = postgres.resetData();
        rabbit.resetAndProvision();
        MessagingProbe.verify(messaging);
        boolean seeded = Maintenance.seedAsyncState(database);
        long deleted = new RedisStringCache(redis, namespace).clearNamespace();
        return "Reset " + database.environment() + " components: PostgreSQL migrations=" + applied
                + ", async runtime state " + (seeded ? "initialized" : "preserved")
                + "; RabbitMQ vhost/accounts recreated; Redis keys deleted=" + deleted;
    }

    static void requireConfirmation(String environment, String confirmation) {
        if (!"dev".equals(environment)) {
            throw new IllegalArgumentException("Reset is only enabled for local development");
        }
        if (!"RESET_DEV".equals(confirmation)) {
            throw new IllegalArgumentException("reset for dev requires --confirm=RESET_DEV");
        }
    }

    private static void requireLocalTargets(MessagingSettings messaging, URI redis) {
        if (!isLoopback(messaging.host()) || !isLoopback(messaging.managementUrl().getHost())
                || !isLoopback(redis.getHost()) || !("redis".equals(redis.getScheme()) || "rediss".equals(redis.getScheme()))) {
            throw new IllegalArgumentException("Reset requires loopback RabbitMQ and Redis endpoints");
        }
        if (Set.of("/", ".", "..").contains(messaging.vhost())) {
            throw new IllegalArgumentException("Reset requires a dedicated RabbitMQ vhost");
        }
    }

    private static boolean isLoopback(String host) {
        return host != null && LOOPBACK.contains(host);
    }
}
