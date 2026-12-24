package io.github.iy88.project2.semantic;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
final class PersonalRecommendationCache {
    // Server time and a bounded expiry sweep keep admission atomic across workers.
    private static final String ADMIT = """
            local now = tonumber(redis.call('TIME')[1])
            local expired = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', now, 'LIMIT', 0, 128)
            for _, key in ipairs(expired) do
              local size = tonumber(redis.call('HGET', KEYS[2], key) or '0')
              redis.call('HINCRBY', KEYS[2], 'bytes', -size)
              redis.call('HDEL', KEYS[2], key)
              redis.call('ZREM', KEYS[1], key)
            end
            local used = tonumber(redis.call('HGET', KEYS[2], 'bytes') or '0')
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[3]) or used + #ARGV[1] > tonumber(ARGV[4])
                or redis.call('HEXISTS', KEYS[2], KEYS[3]) == 1 then return 0 end
            local ttl = tonumber(ARGV[2])
            redis.call('ZREMRANGEBYSCORE', KEYS[4], '-inf', now)
            if redis.call('ZCARD', KEYS[4]) >= 64 then return 0 end
            redis.call('ZADD', KEYS[4], now + ttl + 1, KEYS[3])
            redis.call('EXPIRE', KEYS[4], ttl + 2)
            redis.call('HSET', KEYS[2], KEYS[3], #ARGV[1])
            redis.call('HINCRBY', KEYS[2], 'bytes', #ARGV[1])
            redis.call('ZADD', KEYS[1], now + ttl + 1, KEYS[3])
            redis.call('EXPIRE', KEYS[1], ttl + 2)
            redis.call('EXPIRE', KEYS[2], ttl + 2)
            redis.call('SET', KEYS[3], ARGV[1], 'EX', ttl)
            return 1
            """;
    private static final String EVICT = """
            for _, key in ipairs(redis.call('ZRANGE', KEYS[3], 0, 63)) do
              local size = tonumber(redis.call('HGET', KEYS[2], key) or '0')
              if size > 0 then redis.call('HINCRBY', KEYS[2], 'bytes', -size) end
              redis.call('HDEL', KEYS[2], key)
              redis.call('ZREM', KEYS[1], key)
              redis.call('DEL', key)
            end
            return redis.call('DEL', KEYS[3])
            """;
    private final StatefulRedisConnection<String, String> redis;
    private final SemanticSettings settings;
    private final String prefix;
    private final JsonMapper json;
    private volatile long unavailableUntil;
    final LongAdder hits = new LongAdder();
    final LongAdder misses = new LongAdder();
    final LongAdder errors = new LongAdder();
    final LongAdder skipped = new LongAdder();

    PersonalRecommendationCache(StatefulRedisConnection<String, String> redis, SemanticSettings settings,
            @Value("${REDIS_NAMESPACE}") String namespace, JsonMapper json) {
        this.redis = redis;
        this.settings = settings;
        this.prefix = namespace + ":{semantic-v1}:";
        this.json = json;
    }

    List<Neighbor> read(UUID account, String query) {
        String key = entry(owner(account), query);
        if (paused()) {
            misses.increment();
            return null;
        }
        try {
            String value = redis.async().get(key).toCompletableFuture()
                    .orTimeout(200, TimeUnit.MILLISECONDS).join();
            if (value != null && value.length() <= 32768) {
                var rows = Arrays.asList(json.readValue(value, Neighbor[].class));
                if (rows.size() <= settings.recommendK && rows.stream().allMatch(Neighbor::valid)) {
                    hits.increment();
                    return rows;
                }
            }
        } catch (RuntimeException unavailable) {
            errors.increment();
            unavailableUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        }
        misses.increment();
        return null;
    }

    static String owner(UUID account) {
        return VectorMath.digest("personal-owner-v1:" + Objects.requireNonNull(account));
    }

    private String entry(String owner, String query) {
        return prefix + owner + ":" + query;
    }

    boolean evict(String owner) {
        try {
            redis.async().<Long>eval(EVICT, ScriptOutputType.INTEGER,
                    new String[] {prefix + "expiry", prefix + "sizes", prefix + "owner:" + owner})
                    .toCompletableFuture().orTimeout(200, TimeUnit.MILLISECONDS).join();
            return true;
        } catch (RuntimeException unavailable) {
            errors.increment();
            return false;
        }
    }

    void put(UUID account, String query, List<Neighbor> rows) {
        String owner = owner(account);
        if (paused()) {
            skipped.increment();
            return;
        }
        try {
            String data = json.writeValueAsString(rows);
            if (rows.size() <= settings.recommendK && data.getBytes(StandardCharsets.UTF_8).length <= 32768) {
                String[] keys = {prefix + "expiry", prefix + "sizes", entry(owner, query),
                        prefix + "owner:" + owner};
                Long written = redis.async().<Long>eval(ADMIT, ScriptOutputType.INTEGER, keys, data,
                        String.valueOf(settings.cacheTtl), String.valueOf(settings.cacheKeys),
                        String.valueOf(settings.cacheBytes))
                        .toCompletableFuture().orTimeout(200, TimeUnit.MILLISECONDS).join();
                if (Long.valueOf(1).equals(written)) {
                    return;
                }
            }
        } catch (RuntimeException unavailable) {
            errors.increment();
            unavailableUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        }
        skipped.increment();
    }

    private boolean paused() {
        return unavailableUntil != 0 && unavailableUntil - System.nanoTime() > 0;
    }
}
