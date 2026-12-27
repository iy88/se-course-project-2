package io.github.iy88.project2.maintenance.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessagingSettingsTest {

    @TempDir
    Path directory;

    @Test
    void loadsRuntimeSettingsAndUsesTheExplicitAdministrator() throws Exception {
        var settings = MessagingSettings.load(write("""
                APP_ENV=dev
                QA_MQ_SHARD_COUNT=1
                RABBITMQ_HOST=127.0.0.1
                RABBITMQ_PORT=5672
                RABBITMQ_MANAGEMENT_URL=http://127.0.0.1:15672
                RABBITMQ_VHOST=/project2
                RABBITMQ_PUBLISHER_USERNAME=publisher
                RABBITMQ_PUBLISHER_PASSWORD=publisher-secret
                RABBITMQ_CONSUMER_USERNAME=consumer
                RABBITMQ_CONSUMER_PASSWORD=consumer-secret
                """), Map.of("RABBITMQ_ADMIN_USERNAME", "ignored"), "admin", "admin-secret");

        assertEquals("admin", settings.adminUsername());
        assertEquals("127.0.0.1", settings.host());
        assertEquals(5672, settings.port());
        assertEquals("/project2", settings.vhost());
        assertEquals("publisher", settings.publisherUsername());
        assertEquals("consumer", settings.consumerUsername());
    }

    @Test
    void rejectsSharedAccountsAndUnsafeManagementUrls() throws Exception {
        var shared = write("""
                APP_ENV=dev
                RABBITMQ_HOST=127.0.0.1
                RABBITMQ_PORT=5672
                RABBITMQ_MANAGEMENT_URL=http://127.0.0.1:15672
                RABBITMQ_VHOST=/project2
                RABBITMQ_PUBLISHER_USERNAME=runtime
                RABBITMQ_PUBLISHER_PASSWORD=secret
                RABBITMQ_CONSUMER_USERNAME=runtime
                RABBITMQ_CONSUMER_PASSWORD=secret
                """);
        assertThrows(IllegalArgumentException.class, () -> MessagingSettings.load(shared, Map.of("RABBITMQ_ADMIN_USERNAME", "ignored"), "admin", "admin-secret"));

        var unsafe = write("""
                APP_ENV=dev
                RABBITMQ_HOST=127.0.0.1
                RABBITMQ_PORT=5672
                RABBITMQ_MANAGEMENT_URL=http://admin:secret@127.0.0.1:15672?bucket=unsafe
                RABBITMQ_VHOST=/project2
                RABBITMQ_PUBLISHER_USERNAME=publisher
                RABBITMQ_PUBLISHER_PASSWORD=secret
                RABBITMQ_CONSUMER_USERNAME=consumer
                RABBITMQ_CONSUMER_PASSWORD=secret
                """);
        assertThrows(IllegalArgumentException.class, () -> MessagingSettings.load(unsafe, Map.of("RABBITMQ_ADMIN_USERNAME", "ignored"), "admin", "admin-secret"));
    }

    @Test
    void requiresExplicitQaShardCountAndRejectsInvalidValues() throws Exception {
        String base = """
                APP_ENV=dev
                RABBITMQ_HOST=127.0.0.1
                RABBITMQ_PORT=5672
                RABBITMQ_MANAGEMENT_URL=http://127.0.0.1:15672
                RABBITMQ_VHOST=/project2
                RABBITMQ_PUBLISHER_USERNAME=publisher
                RABBITMQ_PUBLISHER_PASSWORD=publisher-secret
                RABBITMQ_CONSUMER_USERNAME=consumer
                RABBITMQ_CONSUMER_PASSWORD=consumer-secret
                """;
        assertThrows(IllegalArgumentException.class, () ->
                MessagingSettings.load(write(base), Map.of(), "admin", "admin-secret"));
        assertThrows(IllegalArgumentException.class, () ->
                MessagingSettings.load(write(base + "QA_MQ_SHARD_COUNT=\n"), Map.of(), "admin", "admin-secret"));

        var configured = MessagingSettings.load(write(base + "QA_MQ_SHARD_COUNT=4\n"),
                Map.of(), "admin", "admin-secret");
        assertEquals(4, configured.qaShardCount());

        assertThrows(IllegalArgumentException.class, () -> MessagingSettings.load(
                write(base + "QA_MQ_SHARD_COUNT=0\n"), Map.of(), "admin", "admin-secret"));
        assertThrows(IllegalArgumentException.class, () -> MessagingSettings.load(
                write(base + "QA_MQ_SHARD_COUNT=not-a-number\n"), Map.of(), "admin", "admin-secret"));
    }

    private Path write(String content) throws Exception {
        var file = directory.resolve("messaging.env");
        Files.writeString(file, content);
        return file;
    }
}
