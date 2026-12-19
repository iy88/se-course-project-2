package io.github.iy88.project2.maintenance.config;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

public record MessagingSettings(String host, int port, String vhost,
        URI managementUrl, String adminUsername, String adminPassword,
        String publisherUsername, String publisherPassword, String consumerUsername, String consumerPassword,
        int qaShardCount) {

    public MessagingSettings(String host, int port, String vhost, URI managementUrl, String adminUsername,
            String adminPassword, String publisherUsername, String publisherPassword, String consumerUsername,
            String consumerPassword) {
        this(host, port, vhost, managementUrl, adminUsername, adminPassword, publisherUsername,
                publisherPassword, consumerUsername, consumerPassword, 1);
    }

    public MessagingSettings {
        if (qaShardCount < 1 || qaShardCount > 256) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be an integer from 1 to 256");
        }
    }

    public static MessagingSettings load(Path file, Map<String, String> environment, String admin, String adminPassword)
            throws IOException {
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

        URI managementUrl = managementUrl(properties);
        String publisher = required(properties, "RABBITMQ_PUBLISHER_USERNAME");
        String consumer = required(properties, "RABBITMQ_CONSUMER_USERNAME");
        if (admin.isBlank() || admin.contains(":") || adminPassword.isBlank()) {
            throw new IllegalArgumentException("RabbitMQ administrator login and password are required");
        }
        if (publisher.equals(consumer) || publisher.equals(admin) || consumer.equals(admin)) {
            throw new IllegalArgumentException("RabbitMQ administrator, publisher, and consumer usernames must differ");
        }
        int port;
        try {
            port = Integer.parseInt(required(properties, "RABBITMQ_PORT"));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("RABBITMQ_PORT must be an integer from 1 to 65535");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("RABBITMQ_PORT must be an integer from 1 to 65535");
        }
        String vhost = required(properties, "RABBITMQ_VHOST");
        if (java.util.Set.of("/", ".", "..").contains(vhost)) {
            throw new IllegalArgumentException("RabbitMQ maintenance requires a dedicated vhost");
        }
        int qaShardCount = qaShardCount(properties);
        return new MessagingSettings(required(properties, "RABBITMQ_HOST"), port, vhost, managementUrl,
                admin, adminPassword,
                publisher, required(properties, "RABBITMQ_PUBLISHER_PASSWORD"),
                consumer, required(properties, "RABBITMQ_CONSUMER_PASSWORD"), qaShardCount);
    }

    private static int qaShardCount(Properties properties) {
        String configured = properties.getProperty("QA_MQ_SHARD_COUNT");
        if (configured == null || configured.isBlank()) {
            return 1;
        }
        int shards;
        try {
            shards = Integer.parseInt(configured.trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be an integer from 1 to 256");
        }
        if (shards < 1 || shards > 256) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be an integer from 1 to 256");
        }
        return shards;
    }

    private static URI managementUrl(Properties properties) {
        // The management endpoint is operator input, not an application runtime dependency.
        String configured = required(properties, "RABBITMQ_MANAGEMENT_URL");
        URI managementUrl;
        try {
            managementUrl = URI.create(configured);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "RABBITMQ_MANAGEMENT_URL must be an absolute HTTP(S) URL without credentials, query, or fragment");
        }
        if (!managementUrl.isAbsolute() || managementUrl.getQuery() != null || managementUrl.getFragment() != null
                || managementUrl.getUserInfo() != null
                || !("http".equals(managementUrl.getScheme()) || "https".equals(managementUrl.getScheme()))) {
            throw new IllegalArgumentException(
                    "RABBITMQ_MANAGEMENT_URL must be an absolute HTTP(S) URL without credentials, query, or fragment");
        }
        return managementUrl;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required for maintenance messaging operations");
        }
        return value;
    }
}
