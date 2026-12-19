package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.stream.SseConnectionLease;
import io.github.iy88.project2.qa.stream.StreamException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Redis ZSET connection leases with server TIME, atomic admission/renewal, and bounded TTL. */
public final class RedisSseConnectionLease implements SseConnectionLease {
    private static final String ACQUIRE = """
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local ttl = tonumber(ARGV[2])
            local maximum = tonumber(ARGV[3])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            if redis.call('ZCARD', KEYS[1]) >= maximum then
              return 0
            end
            local expiry = now + ttl
            redis.call('ZADD', KEYS[1], expiry, ARGV[1])
            local top = redis.call('ZREVRANGE', KEYS[1], 0, 0, 'WITHSCORES')
            local maxExpiry = tonumber(top[2])
            local keyTtl = math.max(ttl, maxExpiry - now + 1000)
            redis.call('PEXPIRE', KEYS[1], keyTtl)
            return 1
            """;
    private static final String RENEW = """
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local ttl = tonumber(ARGV[2])
            local existing = redis.call('ZSCORE', KEYS[1], ARGV[1])
            if not existing or tonumber(existing) <= now then
              redis.call('ZREM', KEYS[1], ARGV[1])
              return 0
            end
            local expiry = now + ttl
            redis.call('ZADD', KEYS[1], expiry, ARGV[1])
            local top = redis.call('ZREVRANGE', KEYS[1], 0, 0, 'WITHSCORES')
            local maxExpiry = tonumber(top[2])
            local keyTtl = math.max(ttl, maxExpiry - now + 1000)
            redis.call('PEXPIRE', KEYS[1], keyTtl)
            return 1
            """;

    private final StatefulRedisConnection<String, String> connection;
    private final String namespace;

    public RedisSseConnectionLease(StatefulRedisConnection<String, String> connection, String namespace) {
        this.connection = Objects.requireNonNull(connection, "connection is required");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.namespace = namespace;
    }

    @Override
    public Optional<String> acquire(UUID accountId, Duration ttl, int maximumConnections) {
        Objects.requireNonNull(accountId, "accountId is required");
        long ttlMillis = positiveMillis(ttl);
        if (maximumConnections < 1) {
            throw new IllegalArgumentException("maximumConnections must be positive");
        }
        String token = UUID.randomUUID().toString();
        try {
            RedisCommands<String, String> commands = commands();
            Long admitted = commands.eval(ACQUIRE, ScriptOutputType.INTEGER,
                    new String[] { key(accountId) }, token, Long.toString(ttlMillis),
                    Integer.toString(maximumConnections));
            return admitted != null && admitted == 1L ? Optional.of(token) : Optional.empty();
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "SSE connection lease store is unavailable", failure);
        }
    }

    @Override
    public boolean renew(UUID accountId, String token, Duration ttl) {
        Objects.requireNonNull(accountId, "accountId is required");
        if (token == null || token.isBlank()) {
            return false;
        }
        long ttlMillis = positiveMillis(ttl);
        try {
            Long renewed = commands().eval(RENEW, ScriptOutputType.INTEGER,
                    new String[] { key(accountId) }, token, Long.toString(ttlMillis));
            return renewed != null && renewed == 1L;
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "SSE connection lease store is unavailable", failure);
        }
    }

    @Override
    public void release(UUID accountId, String token) {
        if (accountId == null || token == null || token.isBlank()) {
            return;
        }
        try {
            RedisCommands<String, String> commands = commands();
            commands.zrem(key(accountId), token);
            Long remaining = commands.zcard(key(accountId));
            if (remaining != null && remaining == 0L) {
                commands.del(key(accountId));
            }
        } catch (RuntimeException ignored) {
            // The lease TTL bounds orphaned entries.
        }
    }

    private RedisCommands<String, String> commands() {
        RedisCommands<String, String> commands = connection.sync();
        if (commands == null) {
            throw new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                    "Redis connection is not available");
        }
        return commands;
    }

    private String key(UUID accountId) {
        return namespace + ":{qa:sse:" + accountId + "}:connections";
    }

    private static long positiveMillis(Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        return Math.max(1L, ttl.toMillis());
    }
}
