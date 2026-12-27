package io.github.iy88.project2.runtime;

import io.github.iy88.project2.core.cache.ProjectionCache;
import io.lettuce.core.api.StatefulRedisConnection;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

/** Version IDs come from the current database read. A cache failure must never replace a database error. */
@Component
public final class RedisProjectionCache implements ProjectionCache {
    private static final int MAX_KEYS = 128;
    private static final int MAX_BYTES = 32 * 1024;
    private static final int TTL_SECONDS = 180;
    private static final int TIMEOUT_MS = 20;
    private final StatefulRedisConnection<String, String> redis;
    private final String prefix;
    private final JsonMapper json;
    private volatile long retryAt;

    public RedisProjectionCache(StatefulRedisConnection<String, String> redis,
            @Value("${REDIS_NAMESPACE}") String namespace, JsonMapper json) {
        this.redis = redis;
        prefix = namespace + ":{projection-v1}:";
        this.json = json;
    }

    @Override
    public <T> Map<UUID, List<T>> load(String family, List<UUID> versions, Class<T> type,
            Function<List<UUID>, Map<UUID, List<T>>> loader) {
        if (versions.isEmpty()) {
            return Map.of();
        }
        if (versions.size() > MAX_KEYS || paused() || writableTransaction()) {
            return loader.apply(versions);
        }
        String base = prefix + family + ":";
        List<UUID> ids = versions.stream().distinct().toList();
        Map<UUID, List<T>> found;
        try {
            found = read(base, ids, type);
        } catch (RuntimeException failure) {
            pause();
            return loader.apply(ids);
        }
        List<UUID> missing = ids.stream().filter(id -> !found.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            Map<UUID, List<T>> fresh = loader.apply(missing);
            Map<UUID, List<T>> pending = new HashMap<>();
            for (UUID id : missing) {
                List<T> items = List.copyOf(fresh.getOrDefault(id, List.of()));
                found.put(id, items);
                pending.put(id, items);
            }
            afterCommit(() -> write(base, pending));
        }
        return found;
    }

    private <T> Map<UUID, List<T>> read(String base, List<UUID> ids, Class<T> type) {
        String[] keys = ids.stream().map(id -> base + id).toArray(String[]::new);
        var values = redis.async().mget(keys).toCompletableFuture().orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).join();
        Map<UUID, List<T>> found = new HashMap<>();
        JavaType payload = json.getTypeFactory().constructParametricType(Payload.class, type);
        for (int i = 0; i < values.size(); i++) {
            var item = values.get(i);
            if (!item.hasValue() || !keys[i].equals(item.getKey())) {
                continue;
            }
            try {
                Payload<T> cached = json.readValue(item.getValue(), payload);
                if (keys[i].equals(cached.key())) {
                    found.put(ids.get(i), List.copyOf(cached.items()));
                }
            } catch (RuntimeException corrupt) {
                // Reload this key from the authoritative projection, preserving other hits.
                continue;
            }
        }
        return found;
    }

    private <T> void write(String base, Map<UUID, List<T>> values) {
        try {
            for (var entry : values.entrySet()) {
                String key = base + entry.getKey();
                String data = json.writeValueAsString(new Payload<>(key, entry.getValue()));
                if (data.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES) {
                    redis.async().setex(key, TTL_SECONDS, data).whenComplete((ok, failure) -> {
                        if (failure != null) {
                            pause();
                        }
                    });
                }
            }
        } catch (RuntimeException failure) {
            pause();
        }
    }

    private static boolean writableTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly();
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private void pause() {
        retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    }

    private boolean paused() {
        return retryAt != 0 && retryAt - System.nanoTime() > 0;
    }

    private record Payload<T>(String key, List<T> items) { }
}
