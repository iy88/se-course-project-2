package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.sync.RedisCommands;

final class MaintenanceReset {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]");
    private static final Set<String> SECRET_OVERRIDES = Set.of("DATABASE_PASSWORD", "DATABASE_OWNER_PASSWORD",
            "RABBITMQ_ADMIN_PASSWORD", "RABBITMQ_PUBLISHER_PASSWORD", "RABBITMQ_CONSUMER_PASSWORD",
            "OSS_ACCESS_KEY_ID", "OSS_ACCESS_KEY_SECRET");

    private MaintenanceReset() {}

    static String run(Path file, Map<String, String> environment, String confirmation)
            throws IOException, SQLException {
        Map<String, String> overrides = new HashMap<>();
        environment.forEach((key, value) -> {
            if ("APP_ENV".equals(key) || SECRET_OVERRIDES.contains(key)) {
                overrides.put(key, value);
            }
        });
        var database = DatabaseSettings.load(file, overrides);
        var messaging = MessagingSettings.load(file, overrides);
        var redisSettings = ResetSettings.load(file, overrides);
        var oss = ExternalSettings.load(file, overrides);
        String materialBucket = oss.verifiedBucket(oss.required("OSS_MATERIAL_BUCKET"));
        String qaBucket = oss.verifiedBucket(oss.required("OSS_QA_BUCKET"));
        database.requiredTopologyVersion();
        URI redisUri = URI.create(redisSettings.redisUrl());
        requireTargets(database, messaging, redisUri);
        String targets = targetManifest(database, messaging, redisSettings, oss, materialBucket, qaBucket);
        String expected = confirmationFor(database.environment(), targets);
        if (confirmation != null) {
            requireConfirmation(expected, confirmation);
        }

        var postgres = new PostgresMaintenance(database);
        var rabbit = new RabbitMqProvisioner(messaging);
        var redisClient = RedisClient.create(redisSettings.redisUrl());
        try (var connection = redisClient.connect();
                var materialClient = oss.openOss(materialBucket);
                var qaClient = oss.openOss(qaBucket)) {
            var material = new OssInventory(materialClient, materialBucket);
            var qa = new OssInventory(qaClient, qaBucket);
            var redis = connection.sync();
            var preview = preflight(postgres, rabbit, redis, material, qa);
            if (confirmation == null) {
                return "Reset preview for " + database.environment() + "\n" + targets
                        + "\nOSS objects: " + materialBucket + "=" + preview.material()
                        + ", " + qaBucket + "=" + preview.qa() + "\nConfirm with --confirm=" + expected;
            }
            try {
                return reset(database, messaging, redisSettings.redisNamespace(), postgres, rabbit, redis, material, qa);
            } catch (IllegalStateException failure) {
                throw new IllegalStateException(failure.getMessage() + " Retry the same targets with --confirm=" + expected);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Component reset was interrupted");
        } catch (IOException | SQLException | RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("Component reset verification or client shutdown failed");
        } finally {
            redisClient.shutdown();
        }
    }

    record OssPreview(OssPurge.Count material, OssPurge.Count qa) {}

    static OssPreview preflight(PostgresMaintenance postgres, RabbitMqProvisioner rabbit,
            RedisCommands<String, String> redis, OssPurge.Inventory material, OssPurge.Inventory qa)
            throws SQLException, IOException, InterruptedException {
        postgres.checkResetTarget();
        rabbit.checkResetTarget();
        if (!"PONG".equals(redis.ping())) {
            throw new IllegalStateException("Redis reset target did not respond to PING");
        }
        return new OssPreview(OssPurge.run(material, false), OssPurge.run(qa, false));
    }

    static String reset(DatabaseSettings database, MessagingSettings messaging, String namespace,
            PostgresMaintenance postgres, RabbitMqProvisioner rabbit, RedisCommands<String, String> redis,
            OssPurge.Inventory material, OssPurge.Inventory qa) {
        String stage = "PostgreSQL cleanup";
        try {
            int applied = postgres.resetData();
            stage = "RabbitMQ reconstruction";
            rabbit.resetAndProvision();
            MessagingProbe.verify(messaging);
            stage = "Redis namespace cleanup";
            long deleted = new RedisStringCache(redis, namespace).clearNamespace();
            stage = "OSS material bucket cleanup";
            var materials = OssPurge.run(material, true);
            stage = "OSS Q&A bucket cleanup";
            var attachments = OssPurge.run(qa, true);
            stage = "PostgreSQL runtime seed";
            boolean seeded = Maintenance.seedAsyncState(database);
            return "Reset " + database.environment() + " components: PostgreSQL migrations=" + applied
                    + ", async runtime state " + (seeded ? "initialized" : "preserved")
                    + "; RabbitMQ vhost/accounts recreated; Redis keys deleted=" + deleted
                    + "; OSS material=" + materials + "; OSS Q&A=" + attachments;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Reset failed during " + stage
                    + ". Earlier steps may have changed data. Keep the application stopped.");
        }
    }

    static String targetManifest(DatabaseSettings database, MessagingSettings messaging, ResetSettings redisSettings,
            ExternalSettings oss, String materialBucket, String qaBucket) {
        var source = database.dataSource();
        var redis = RedisURI.create(redisSettings.redisUrl());
        var materialTarget = oss.ossTarget(materialBucket);
        var qaTarget = oss.ossTarget(qaBucket);
        return String.join("\n",
                "PostgreSQL hosts=" + Arrays.toString(source.getServerNames())
                        + " ports=" + Arrays.toString(source.getPortNumbers()) + " database=" + source.getDatabaseName()
                        + " owner=" + database.owner() + " app=" + database.username(),
                "RabbitMQ AMQP=" + messaging.host() + ":" + messaging.port() + " vhost=" + messaging.vhost(),
                "RabbitMQ Management=" + messaging.managementUrl() + " admin=" + messaging.adminUsername()
                        + " publisher=" + messaging.publisherUsername() + " consumer=" + messaging.consumerUsername()
                        + " topology=" + database.requiredTopologyVersion(),
                "Redis " + (redis.isSsl() ? "rediss://" : "redis://") + redis.getHost() + ":" + redis.getPort()
                        + " db=" + redis.getDatabase() + " namespace=" + redisSettings.redisNamespace(),
                "OSS material=" + materialTarget.endpoint() + "/" + materialBucket,
                "OSS Q&A=" + qaTarget.endpoint() + "/" + qaBucket);
    }

    static String confirmationFor(String environment, String targets) {
        String prefix = switch (environment) {
            case "dev" -> "RESET_DEV";
            case "prod" -> "RESET_PROD";
            default -> throw new IllegalArgumentException("Reset requires APP_ENV=dev or prod");
        };
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(targets.getBytes(StandardCharsets.UTF_8));
            return prefix + "-" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    static void requireConfirmation(String expected, String confirmation) {
        if (!expected.equals(confirmation)) {
            throw new IllegalArgumentException("Reset confirmation does not match the configured targets; rerun the preview");
        }
    }

    private static void requireTargets(DatabaseSettings database, MessagingSettings messaging, URI redis) {
        if (redis.getHost() == null || !("redis".equals(redis.getScheme()) || "rediss".equals(redis.getScheme()))) {
            throw new IllegalArgumentException("Reset requires a Redis or Redis TLS URL with a host");
        }
        if (Set.of("/", ".", "..").contains(messaging.vhost())) {
            throw new IllegalArgumentException("Reset requires a dedicated RabbitMQ vhost");
        }
        if ("dev".equals(database.environment())) {
            database.requireLocalFixtureDatabase();
            if (!isLoopback(messaging.host()) || !isLoopback(messaging.managementUrl().getHost())
                    || !isLoopback(redis.getHost())) {
                throw new IllegalArgumentException("Development reset requires loopback RabbitMQ and Redis endpoints");
            }
        }
    }

    private static boolean isLoopback(String host) {
        return host != null && LOOPBACK.contains(host);
    }
}
