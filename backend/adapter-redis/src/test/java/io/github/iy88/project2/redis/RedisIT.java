package io.github.iy88.project2.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.UUID;

import io.lettuce.core.RedisClient;
import org.junit.jupiter.api.Test;

class RedisIT {

    @Test
    void storesDeletesAndExpiresNamespacedKeys() throws Exception {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.envFile")))) {
            properties.load(reader);
        }
        String url = properties.getProperty("REDIS_URL", "");
        assertThat(url).matches("redis://(?:127\\.0\\.0\\.1|\\[::1\\]):[0-9]+(?:/[0-9]+)?");
        var client = RedisClient.create(url);
        try (var connection = client.connect()) {
            var commands = connection.sync();
            assertThat(commands.info("server")).contains("redis_version:8.");
            String namespace = "project2-it-" + UUID.randomUUID();
            var cache = new RedisStringCache(commands, namespace);

            cache.put("key", "value", Duration.ofSeconds(30));
            assertThat(cache.get("key")).contains("value");
            assertThat(commands.pttl(namespace + ":key")).isBetween(1L, 30_000L);
            assertThat(cache.delete("key")).isTrue();
            assertThat(cache.delete("key")).isFalse();
            assertThat(cache.get("key")).isEmpty();

            cache.put("key", "value", Duration.ofMillis(300));
            await().atMost(Duration.ofSeconds(5)).until(() -> cache.get("key").isEmpty());
        } finally {
            client.shutdown();
        }
    }
}
