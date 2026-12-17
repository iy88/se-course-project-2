package io.github.iy88.project2.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;

import io.lettuce.core.RedisClient;
import org.junit.jupiter.api.Test;

class RedisIT {

    @Test
    void clearsOnlyTheConfiguredNamespace() throws Exception {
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
            String namespace = "课笺:it:" + UUID.randomUUID();
            assertThatThrownBy(() -> new RedisNamespace(commands, " "))
                    .isInstanceOf(IllegalArgumentException.class);
            var literal = new RedisNamespace(commands, namespace + "[?]*");
            String literalKey = namespace + "[?]*:key";
            String globNeighborKey = namespace + "?neighbor:key";
            String prefixNeighborKey = namespace + "[?]*-neighbor:key";
            commands.set(literalKey, "target");
            commands.set(globNeighborKey, "glob neighbor");
            commands.set(prefixNeighborKey, "prefix neighbor");
            try {
                assertThat(literal.clearNamespace()).isEqualTo(1);
                assertThat(commands.get(literalKey)).isNull();
                assertThat(commands.get(globNeighborKey)).isEqualTo("glob neighbor");
                assertThat(commands.get(prefixNeighborKey)).isEqualTo("prefix neighbor");
            } finally {
                commands.del(globNeighborKey, prefixNeighborKey);
            }
        } finally {
            client.shutdown();
        }
    }
}
