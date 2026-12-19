package io.github.iy88.project2.redis;

import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.Objects;

public final class RedisNamespace {

    private final RedisCommands<String, String> commands;
    private final String namespace;

    public RedisNamespace(RedisCommands<String, String> commands, String namespace) {
        this.commands = Objects.requireNonNull(commands, "commands");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("Redis namespace must not be blank");
        }
        this.namespace = namespace;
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
}
