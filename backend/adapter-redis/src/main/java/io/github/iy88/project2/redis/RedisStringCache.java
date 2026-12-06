package io.github.iy88.project2.redis;

import java.time.Duration;
import java.util.Optional;

import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.sync.RedisCommands;

public final class RedisStringCache {

    private final RedisCommands<String, String> commands;
    private final String namespace;

    public RedisStringCache(RedisCommands<String, String> commands, String namespace) {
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

    public long clearNamespace() {
        long deleted = 0;
        String prefix = namespace + ":";
        String pattern = prefix.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
                .replace("[", "\\[").replace("]", "\\]");
        var args = ScanArgs.Builder.matches(pattern + "*").limit(500);
        var cursor = ScanCursor.INITIAL;
        do {
            var batch = commands.scan(cursor, args);
            String[] keys = batch.getKeys().stream().filter(key -> key.startsWith(prefix)).toArray(String[]::new);
            if (keys.length > 0) {
                deleted += commands.unlink(keys);
            }
            cursor = batch;
        } while (!cursor.isFinished());
        return deleted;
    }

    private String namespaced(String key) {
        if (key.isBlank()) {
            throw new IllegalArgumentException("Cache key must not be blank");
        }
        return namespace + ":" + key;
    }
}
