package io.github.iy88.project2.redis;

import java.time.Duration;
import java.util.Optional;

import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;

public final class RedisStringCache {

    private final RedisCommands<String, String> commands;
    private final String namespace;

    public RedisStringCache(RedisCommands<String, String> commands, String namespace) {
        if (!namespace.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("Redis namespace must contain only letters, digits, dots, underscores or hyphens");
        }
        this.commands = commands;
        this.namespace = namespace;
    }

    public void put(String key, String value, Duration ttl) {
        long milliseconds = ttl.toMillis();
        if (milliseconds <= 0) {
            throw new IllegalArgumentException("Cache TTL must be at least one millisecond");
        }
        commands.set(namespaced(key), value, SetArgs.Builder.px(milliseconds));
    }

    public Optional<String> get(String key) {
        return Optional.ofNullable(commands.get(namespaced(key)));
    }

    public boolean delete(String key) {
        return commands.del(namespaced(key)) == 1;
    }

    private String namespaced(String key) {
        if (key.isBlank()) {
            throw new IllegalArgumentException("Cache key must not be blank");
        }
        return namespace + ":" + key;
    }
}
