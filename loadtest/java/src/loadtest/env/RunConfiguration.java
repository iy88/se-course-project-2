package loadtest.env;

import io.github.iy88.project2.maintenance.config.ExternalSettings;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

final class RunConfiguration {
    static final String RUNTIME_FILE = ".env.loadtest";
    static final String MANIFEST_FILE = "ownership.properties";
    static final Set<java.nio.file.attribute.PosixFilePermission> PRIVATE_FILE = PosixFilePermissions.fromString("rw-------");
    static final Set<java.nio.file.attribute.PosixFilePermission> PRIVATE_DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]");
    private static final Pattern DB_URL = Pattern.compile(
            "(jdbc:postgresql://(?:127\\.0\\.0\\.1|\\[::1\\]):([0-9]{1,5})/)[a-zA-Z0-9_-]{1,63}");
    static final List<String> TARGET_KEYS = List.of("APP_ENV", "DATABASE_URL",
            "DATABASE_OWNER_USERNAME", "DATABASE_USERNAME", "REDIS_URL", "REDIS_NAMESPACE",
            "RABBITMQ_MANAGEMENT_URL", "RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_VHOST",
            "RABBITMQ_PUBLISHER_USERNAME", "RABBITMQ_CONSUMER_USERNAME",
            "ELASTICSEARCH_URL", "ELASTICSEARCH_USERNAME", "ELASTICSEARCH_INDEX_PREFIX",
            "OSS_REGION", "OSS_ENDPOINT", "OSS_MATERIAL_BUCKET", "OSS_QA_BUCKET", "OSS_QA_REGION",
            "OSS_QA_ENDPOINT", "OSS_PREFIX");

    private RunConfiguration() {}

    static String identifier(Path run) throws IOException {
        require(run.isAbsolute() && run.equals(run.normalize()) && run.getFileName() != null
                && run.getFileName().toString().matches("[0-9a-f]{16}"), "Invalid absolute run directory");
        require(Files.isDirectory(run, LinkOption.NOFOLLOW_LINKS)
                && run.toRealPath().equals(run), "Run directory must exist at its real path");
        require(Files.getPosixFilePermissions(run).equals(PRIVATE_DIRECTORY),
                "Run directory must have mode 0700");
        return run.getFileName().toString();
    }

    static Properties read(Path file, boolean restricted) throws IOException {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Required configuration file is missing");
        if (restricted) {
            require(Files.getPosixFilePermissions(file).equals(PRIVATE_FILE),
                    "Private configuration file must have mode 0600");
        }
        Properties values = new Properties();
        try (var reader = new java.io.InputStreamReader(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), java.nio.charset.StandardCharsets.UTF_8)) {
            values.load(reader);
        }
        return values;
    }

    static Properties derive(Properties dev, Properties schema, String id) {
        validateTargets(dev);
        Properties runtime = new Properties();
        for (String key : dev.stringPropertyNames()) {
            if (schema.containsKey(key) || Set.of("OSS_QA_REGION", "OSS_QA_ENDPOINT").contains(key)) {
                runtime.setProperty(key, dev.getProperty(key));
            }
        }
        var database = DB_URL.matcher(required(dev, "DATABASE_URL"));
        require(database.matches(), "DATABASE_URL requires a loopback development database");
        runtime.setProperty("DATABASE_URL", database.group(1) + name(id));
        runtime.setProperty("DATABASE_USERNAME", name(id) + "_app");
        runtime.setProperty("DATABASE_OWNER_USERNAME", name(id) + "_owner");
        runtime.setProperty("REDIS_NAMESPACE", name(id));
        runtime.setProperty("RABBITMQ_VHOST", "/" + name(id));
        runtime.setProperty("RABBITMQ_PUBLISHER_USERNAME", name(id) + "_pub");
        runtime.setProperty("RABBITMQ_CONSUMER_USERNAME", name(id) + "_sub");
        runtime.setProperty("ELASTICSEARCH_USERNAME", name(id) + "_search");
        runtime.setProperty("ELASTICSEARCH_INDEX_PREFIX", "rag-chunks-glt-" + id + "-");
        runtime.setProperty("OSS_PREFIX", "project2-loadtest/" + id);
        for (String task : List.of("VECTOR", "NETWORK", "PERSONAL", "CORPUS")) {
            runtime.setProperty("SEMANTIC_" + task + "_WINDOW_SECONDS", "1");
        }
        runtime.setProperty("MODEL_QUOTA_GROUP", name(id));
        runtime.setProperty("EMBEDDING_QUOTA_GROUP", name(id));
        runtime.setProperty("DASHSCOPE_BASE_URL", "http://127.0.0.1:19090/api/v1");
        runtime.setProperty("DASHSCOPE_API_KEY", "loadtest-placeholder");
        runtime.setProperty("SMTP_HOST", "127.0.0.1");
        runtime.setProperty("SMTP_PORT", "1");
        runtime.setProperty("SMTP_USERNAME", "loadtest-placeholder");
        runtime.setProperty("SMTP_PASSWORD", "loadtest-placeholder");
        runtime.setProperty("SMTP_FROM", "loadtest@example.invalid");
        for (String key : List.of("DATABASE_PASSWORD", "DATABASE_OWNER_PASSWORD", "RABBITMQ_PUBLISHER_PASSWORD",
                "RABBITMQ_CONSUMER_PASSWORD", "ELASTICSEARCH_PASSWORD",
                "SESSION_ENTRY_SIGNING_KEY", "ACCOUNT_VERIFICATION_KEY")) {
            runtime.setProperty(key, newSecret());
        }
        validateTargets(runtime);
        for (String key : List.of("DATABASE_URL", "DATABASE_USERNAME", "DATABASE_OWNER_USERNAME",
                "RABBITMQ_VHOST", "RABBITMQ_PUBLISHER_USERNAME", "RABBITMQ_CONSUMER_USERNAME",
                "ELASTICSEARCH_USERNAME", "ELASTICSEARCH_INDEX_PREFIX", "REDIS_NAMESPACE", "OSS_PREFIX")) {
            require(!required(runtime, key).equals(dev.getProperty(key)), "Generated target overlaps development settings");
        }
        String devRedis = required(dev, "REDIS_NAMESPACE") + ":";
        String devSearch = required(dev, "ELASTICSEARCH_INDEX_PREFIX");
        String devOss = required(dev, "OSS_PREFIX") + "/";
        require(disjoint(devRedis, required(runtime, "REDIS_NAMESPACE") + ":")
                && disjoint(devSearch, required(runtime, "ELASTICSEARCH_INDEX_PREFIX"))
                && disjoint(devOss, required(runtime, "OSS_PREFIX") + "/"),
                "Generated prefix overlaps development settings");
        return runtime;
    }

    private static boolean disjoint(String left, String right) {
        return !left.startsWith(right) && !right.startsWith(left);
    }

    static void validateTargets(Properties properties) {
        require("dev".equals(properties.getProperty("APP_ENV")), "Load testing requires APP_ENV=dev");
        var database = DB_URL.matcher(required(properties, "DATABASE_URL"));
        require(database.matches(), "DATABASE_URL requires a loopback database with an explicit port");
        port(database.group(2), "DATABASE_URL");
        localHttp(properties, "RABBITMQ_MANAGEMENT_URL");
        localHttp(properties, "ELASTICSEARCH_URL");
        require(LOOPBACK.contains(required(properties, "RABBITMQ_HOST")), "RABBITMQ_HOST must be loopback");
        port(required(properties, "RABBITMQ_PORT"), "RABBITMQ_PORT");
        URI redis = uri(properties, "REDIS_URL");
        require(Set.of("redis", "rediss").contains(redis.getScheme()) && LOOPBACK.contains(redis.getHost())
                && redis.getRawQuery() == null && redis.getRawFragment() == null
                && (redis.getRawPath().isEmpty() || redis.getRawPath().matches("/[0-9]{1,3}")),
                "REDIS_URL must use a loopback Redis endpoint and numeric database");
        if (redis.getPort() != -1) {
            port(Integer.toString(redis.getPort()), "REDIS_URL");
        }
        var oss = new ExternalSettings(properties);
        for (String key : List.of("OSS_MATERIAL_BUCKET", "OSS_QA_BUCKET")) {
            String bucket = oss.verifiedBucket(required(properties, key));
            var endpoint = oss.ossTarget(bucket);
            require(endpoint.region().matches("[a-z0-9-]+"), "Invalid OSS region");
            var uri = uri(endpoint.endpoint(), "OSS endpoint");
            require("https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getHost().endsWith(".aliyuncs.com") && uri.getHost().startsWith("oss-")
                    && origin(uri), "OSS endpoint must be an Aliyun HTTPS service origin");
        }
        required(properties, "OSS_ACCESS_KEY_ID");
        required(properties, "OSS_ACCESS_KEY_SECRET");
    }

    static String name(String id) {
        require(id.matches("[0-9a-f]{16}"), "Invalid run identifier");
        return "p2lt_" + id;
    }

    static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        require(value != null && !value.isBlank(), "Missing " + key);
        return value;
    }

    static String newSecret() {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    static void require(boolean valid, String message) {
        if (!valid) {
            throw new ValidationFailure(message);
        }
    }

    static final class ValidationFailure extends IllegalArgumentException {
        ValidationFailure(String message) {
            super(message);
        }
    }

    private static URI uri(Properties properties, String key) {
        return uri(required(properties, key), key);
    }

    private static URI uri(String value, String key) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException failure) {
            throw new ValidationFailure("Invalid " + key);
        }
    }

    private static boolean origin(URI uri) {
        return uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && uri.getRawPath().matches("/?");
    }

    private static void localHttp(Properties properties, String key) {
        var uri = uri(properties, key);
        require(Set.of("http", "https").contains(uri.getScheme()) && LOOPBACK.contains(uri.getHost()) && origin(uri),
                key + " must be a loopback HTTP(S) origin");
        port(Integer.toString(uri.getPort()), key);
    }

    private static void port(String value, String key) {
        require(value.matches("[0-9]{1,5}"), "Invalid port for " + key);
        int number = Integer.parseInt(value);
        require(number > 0 && number <= 65535, "Invalid port for " + key);
    }
}
