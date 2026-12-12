package io.github.iy88.project2.maintenance.reset;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.maintenance.config.ResetSettings;
import io.github.iy88.project2.maintenance.database.AsyncRuntimeInitializer;
import io.github.iy88.project2.maintenance.database.PostgresMaintenance;
import io.github.iy88.project2.maintenance.messaging.MessagingProbe;
import io.github.iy88.project2.maintenance.messaging.RabbitMqProvisioner;
import io.github.iy88.project2.maintenance.search.ElasticsearchProvisioner;
import io.github.iy88.project2.maintenance.search.ElasticsearchReset;
import io.github.iy88.project2.maintenance.storage.OssInventory;
import io.github.iy88.project2.maintenance.storage.OssPurge;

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
import java.util.concurrent.TimeoutException;

import io.github.iy88.project2.redis.RedisNamespace;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.sync.RedisCommands;

public final class MaintenanceReset {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]");
    private static final Set<String> SECRET_OVERRIDES = Set.of("DATABASE_PASSWORD", "DATABASE_OWNER_PASSWORD",
            "RABBITMQ_PUBLISHER_PASSWORD", "RABBITMQ_CONSUMER_PASSWORD",
            "OSS_ACCESS_KEY_ID", "OSS_ACCESS_KEY_SECRET");

    private MaintenanceReset() {}

    @FunctionalInterface
    public interface Confirmation {
        String read(String preview);
    }

    public static void checkPostgresAdministrator(Path file, Map<String, String> environment,
            String administrator, char[] password) throws IOException, SQLException {
        var database = DatabaseSettings.load(file, resetOverrides(environment));
        if ("dev".equals(database.environment())) {
            database.requireLocalDevelopmentDatabase();
        }
        new PostgresMaintenance(database).checkResetAdministrator(administrator, password);
    }

    public static void checkRabbitAdministrator(Path file, Map<String, String> environment,
            String administrator, String password) throws IOException {
        var overrides = resetOverrides(environment);
        var database = DatabaseSettings.load(file, overrides);
        var messaging = MessagingSettings.load(file, overrides, administrator, password);
        var settings = ResetSettings.load(file, overrides);
        requireTargets(database, messaging, URI.create(settings.redisUrl()), settings.search().endpoint());
        try {
            new RabbitMqProvisioner(messaging).checkResetTarget();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("RabbitMQ reset preflight was interrupted", failure);
        }
    }

    private static Map<String, String> resetOverrides(Map<String, String> environment) {
        Map<String, String> overrides = new HashMap<>();
        environment.forEach((key, value) -> {
            if ("APP_ENV".equals(key) || SECRET_OVERRIDES.contains(key)) {
                overrides.put(key, value);
            }
        });
        return overrides;
    }

    public enum OssMode {
        PREFIX, BUCKET;

        String prefix(ExternalSettings oss) {
            if (this == BUCKET) {
                return null;
            }
            String configured = oss.required("OSS_PREFIX");
            if (configured.startsWith("/") || configured.endsWith("/")) {
                throw new IllegalArgumentException("OSS_PREFIX must not start or end with a slash");
            }
            return configured + "/";
        }
    }

    public static String run(Path file, Map<String, String> environment, OssMode ossMode,
            Confirmation confirmation,
            String postgresAdmin, char[] postgresPassword, String rabbitAdmin, String rabbitPassword,
            String searchAdmin, String searchPassword)
            throws IOException, SQLException {
        var overrides = resetOverrides(environment);
        var database = DatabaseSettings.load(file, overrides);
        var messaging = MessagingSettings.load(file, overrides, rabbitAdmin, rabbitPassword);
        var settings = ResetSettings.load(file, overrides);
        var oss = ExternalSettings.load(file, overrides);
        String materialBucket = oss.verifiedBucket(oss.required("OSS_MATERIAL_BUCKET"));
        String qaBucket = oss.verifiedBucket(oss.required("OSS_QA_BUCKET"));
        String prefix = ossMode.prefix(oss);
        database.requiredTopologyVersion();
        var search = settings.search();
        requireTargets(database, messaging, URI.create(settings.redisUrl()), search.endpoint());
        var postgres = new PostgresMaintenance(database);
        postgres.checkResetAdministrator(postgresAdmin, postgresPassword);
        var roleSettings = ElasticsearchProvisioner.Settings.load(file, overrides);
        if (!search.equals(roleSettings.target())) {
            throw new IllegalStateException("Elasticsearch target changed during reset");
        }
        var provisioner = new ElasticsearchProvisioner(roleSettings);
        provisioner.preview(searchAdmin, searchPassword);
        try (var rest = search.connect(searchAdmin, searchPassword)) {
            var elasticsearch = new ElasticsearchReset(rest, search.prefix());
            var searchPreview = elasticsearch.preview();
            String targets = targetManifest(database, messaging, settings, oss, materialBucket, qaBucket)
                    + "\nPostgreSQL DROP DATABASE and rebuild, administrator=" + postgresAdmin
                    + ", cluster/database=" + postgres.resetIdentity()
                    + "\nElasticsearch provision runtime user=" + roleSettings.runtimeUsername()
                    + (prefix == null ? "\nOSS mode=bucket (whole buckets)" : "\nOSS mode=prefix, object prefix=" + prefix)
                    + "\n" + search.manifest(searchPreview.clusterUuid(), searchAdmin);
            String expected = confirmationFor(database.environment(), targets);
            var request = new ResetRequest(targets, expected, false, materialBucket, qaBucket);
            String preview = runComponents(postgres, database, messaging, settings, oss, elasticsearch, searchPreview,
                    request, prefix);
            if (confirmation == null) {
                return preview;
            }
            String response = confirmation.read(preview);
            if (response == null || response.isBlank()) {
                return "Reset cancelled";
            }
            requireConfirmation(expected, response);
            postgres.checkResetTarget();
            var executionPreview = elasticsearch.preview();
            if (!searchPreview.clusterUuid().equals(executionPreview.clusterUuid())) {
                throw new IllegalStateException("Elasticsearch cluster changed after preview");
            }
            provisioner.initialize(searchAdmin, searchPassword);
            var execution = new ResetRequest(targets, expected, true, materialBucket, qaBucket);
            return runComponents(postgres, database, messaging, settings, oss, elasticsearch, executionPreview, execution, prefix);
        }
    }

    private static String runComponents(PostgresMaintenance postgres,
            DatabaseSettings database, MessagingSettings messaging, ResetSettings settings,
            ExternalSettings oss, ElasticsearchReset elasticsearch,
            ElasticsearchReset.Preview searchPreview, ResetRequest request, String prefix)
            throws IOException, SQLException {
        var rabbit = new RabbitMqProvisioner(messaging);
        var redisClient = RedisClient.create(settings.redisUrl());
        try (var connection = redisClient.connect();
                var materialClient = oss.openOss(request.materialBucket());
                var qaClient = oss.openOss(request.qaBucket())) {
            var material = new OssInventory(materialClient, request.materialBucket(), prefix);
            var qa = new OssInventory(qaClient, request.qaBucket(), prefix);
            var redis = connection.sync();
            return execute(database, messaging, settings.redisNamespace(), postgres, rabbit, redis, material, qa,
                    elasticsearch, searchPreview, request);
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

    record ResetRequest(String targets, String expected, boolean confirmed, String materialBucket, String qaBucket) {}

    record OssPreview(long material, long qa) {}

    static String execute(DatabaseSettings database, MessagingSettings messaging, String namespace,
            PostgresMaintenance postgres, RabbitMqProvisioner rabbit, RedisCommands<String, String> redis,
            OssPurge.Inventory material, OssPurge.Inventory qa, ElasticsearchReset elasticsearch,
            ElasticsearchReset.Preview searchPreview, ResetRequest request)
            throws SQLException, IOException, InterruptedException {
        var preview = preflight(postgres, rabbit, messaging, redis, material, qa);
        if (!request.confirmed()) {
            return "Reset preview for " + database.environment() + "\n" + request.targets()
                    + "\nOSS objects: " + request.materialBucket() + "=" + preview.material()
                    + ", " + request.qaBucket() + "=" + preview.qa() + "\nElasticsearch indexes: " + searchPreview.indexes()
                    + "\nConfirm with --confirm=" + request.expected();
        }
        try {
            return reset(database, messaging, namespace, postgres, rabbit, redis, material, qa,
                    elasticsearch, searchPreview);
        } catch (IllegalStateException failure) {
            throw new IllegalStateException(failure.getMessage() + " Retry the same targets with --confirm="
                    + request.expected());
        }
    }

    public static OssPreview preflight(PostgresMaintenance postgres, RabbitMqProvisioner rabbit, MessagingSettings messaging,
            RedisCommands<String, String> redis, OssPurge.Inventory material, OssPurge.Inventory qa)
            throws SQLException, IOException, InterruptedException {
        postgres.checkResetTarget();
        rabbit.checkResetTarget();
        verifyRuntimeAccounts(messaging);
        if (!"PONG".equals(redis.ping())) {
            throw new IllegalStateException("Redis reset target did not respond to PING");
        }
        return new OssPreview(OssPurge.run(material, false), OssPurge.run(qa, false));
    }

    private static void verifyRuntimeAccounts(MessagingSettings messaging) {
        try {
            MessagingProbe.verify(messaging);
        } catch (IOException | TimeoutException failure) {
            throw new IllegalStateException("RabbitMQ runtime login to the target vhost failed. "
                    + "Check the configured passwords and permissions. If topology is incomplete, run mq init before retrying reset.");
        }
    }

    static String reset(DatabaseSettings database, MessagingSettings messaging, String namespace,
            PostgresMaintenance postgres, RabbitMqProvisioner rabbit, RedisCommands<String, String> redis,
            OssPurge.Inventory material, OssPurge.Inventory qa, ElasticsearchReset elasticsearch,
            ElasticsearchReset.Preview searchPreview) {
        String stage = "PostgreSQL cleanup";
        try {
            int applied = postgres.resetData();
            stage = "RabbitMQ reconstruction";
            rabbit.resetAndProvision();
            MessagingProbe.verify(messaging);
            stage = "Redis namespace cleanup";
            long deleted = new RedisNamespace(redis, namespace).clearNamespace();
            stage = "OSS material bucket cleanup";
            long materials = OssPurge.run(material, true);
            stage = "OSS Q&A bucket cleanup";
            long attachments = OssPurge.run(qa, true);
            stage = "Elasticsearch index cleanup";
            int indexes = elasticsearch.clear(searchPreview);
            stage = "PostgreSQL runtime initialization";
            boolean initialized = AsyncRuntimeInitializer.initialize(database);
            postgres.completeReset();
            return "Reset " + database.environment() + " components: PostgreSQL migrations=" + applied
                    + ", async runtime state " + (initialized ? "initialized" : "preserved")
                    + "; RabbitMQ vhost recreated and runtime permissions restored; Redis keys deleted=" + deleted
                    + "; OSS material=" + materials + "; OSS Q&A=" + attachments
                    + "; Elasticsearch indexes deleted=" + indexes;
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

    private static void requireTargets(DatabaseSettings database, MessagingSettings messaging, URI redis,
            URI elasticsearch) {
        if (redis.getHost() == null || !("redis".equals(redis.getScheme()) || "rediss".equals(redis.getScheme()))) {
            throw new IllegalArgumentException("Reset requires a Redis or Redis TLS URL with a host");
        }
        if ("dev".equals(database.environment())) {
            database.requireLocalDevelopmentDatabase();
            if (!isLoopback(messaging.host()) || !isLoopback(messaging.managementUrl().getHost())
                    || !isLoopback(redis.getHost()) || !isLoopback(elasticsearch.getHost())) {
                throw new IllegalArgumentException("Development reset requires loopback RabbitMQ, Redis and Elasticsearch endpoints");
            }
        }
    }

    private static boolean isLoopback(String host) {
        return host != null && LOOPBACK.contains(host);
    }
}
