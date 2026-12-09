package io.github.iy88.project2.maintenance.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;

import org.postgresql.ds.PGSimpleDataSource;

public record DatabaseSettings(String url, String username, String password, String environment,
        String owner, String ownerPassword, String topologyVersion, Duration invitationTtl) {

    public static DatabaseSettings load(Path file, Map<String, String> environment) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        String mode = properties.getProperty("APP_ENV");
        if (!"dev".equals(mode) && !"prod".equals(mode)) {
            throw new IllegalArgumentException("Set APP_ENV=dev or APP_ENV=prod in the specified environment file");
        }
        String processMode = environment.get("APP_ENV");
        if (processMode != null && !mode.equals(processMode)) {
            throw new IllegalArgumentException("APP_ENV conflicts with the environment file");
        }
        environment.forEach(properties::setProperty);
        return new DatabaseSettings(required(properties, "DATABASE_URL"),
                required(properties, "DATABASE_USERNAME"), properties.getProperty("DATABASE_PASSWORD"),
                mode, properties.getProperty("DATABASE_OWNER_USERNAME"),
                properties.getProperty("DATABASE_OWNER_PASSWORD"), properties.getProperty("RABBITMQ_TOPOLOGY_VERSION"),
                invitationTtl(properties));
    }

    public String requiredTopologyVersion() {
        if (topologyVersion == null || topologyVersion.isBlank()) {
            throw new IllegalArgumentException("RABBITMQ_TOPOLOGY_VERSION is required for db init and reset");
        }
        return topologyVersion;
    }

    public PGSimpleDataSource dataSource() {
        return dataSource(username, password);
    }

    public PGSimpleDataSource ownerDataSource() {
        if (owner == null || owner.isBlank() || ownerPassword == null || ownerPassword.isBlank()) {
            throw new IllegalArgumentException("DATABASE_OWNER_USERNAME and DATABASE_OWNER_PASSWORD are required");
        }
        if (username.equals(owner)) {
            throw new IllegalArgumentException("DATABASE_OWNER_USERNAME must differ from DATABASE_USERNAME");
        }
        return dataSource(owner, ownerPassword);
    }

    public PGSimpleDataSource dataSource(String login, String secret) {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(login);
        source.setPassword(secret);
        return source;
    }

    public void requireLocalDevelopmentDatabase() {
        if (!"dev".equals(environment)) {
            throw new IllegalArgumentException("Development reset and PostgreSQL integration tests require APP_ENV=dev");
        }
        if (!url.matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|\\[::1\\]):[0-9]+/[^/?#\\s]+")) {
            throw new IllegalArgumentException(
                    "Development reset and PostgreSQL integration tests require a loopback URL with an explicit port and no JDBC options");
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    private static Duration invitationTtl(Properties properties) {
        String value = properties.getProperty("ACCOUNT_INVITATION_TTL", "P1D");
        try {
            Duration duration = Duration.parse(value);
            if (duration.isZero() || duration.isNegative()) {
                throw new IllegalArgumentException("ACCOUNT_INVITATION_TTL must be greater than zero");
            }
            return duration;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("ACCOUNT_INVITATION_TTL must be an ISO-8601 duration", invalid);
        }
    }
}
