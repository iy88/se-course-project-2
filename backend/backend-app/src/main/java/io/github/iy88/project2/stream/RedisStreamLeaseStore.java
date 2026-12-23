package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.stream.StreamException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Redis ZSET leases for user, session and instance SSE connection limits. */
public final class RedisStreamLeaseStore implements QaPorts.StreamLeasePort {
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
    private static final String RENEW_ALL = """
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local ttl = tonumber(ARGV[1])
            for i = 1, #KEYS do
              local existing = redis.call('ZSCORE', KEYS[i], ARGV[i + 1])
              if not existing or tonumber(existing) <= now then
                return 0
              end
            end
            for i = 1, #KEYS do
              redis.call('ZADD', KEYS[i], now + ttl, ARGV[i + 1])
              local top = redis.call('ZREVRANGE', KEYS[i], 0, 0, 'WITHSCORES')
              local maxExpiry = tonumber(top[2])
              local keyTtl = math.max(ttl, maxExpiry - now + 1000)
              redis.call('PEXPIRE', KEYS[i], keyTtl)
            end
            return 1
            """;

    private final StatefulRedisConnection<String, String> connection;
    private final String namespace;

    public RedisStreamLeaseStore(StatefulRedisConnection<String, String> connection, String namespace) {
        this.connection = Objects.requireNonNull(connection, "connection is required");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.namespace = namespace;
    }

    @Override
    public Optional<QaPorts.StreamLease> acquire(QaPorts.StreamLeaseKind kind, UUID subjectId,
            Duration ttl, int maximumConnections) {
        Objects.requireNonNull(kind, "kind is required");
        Objects.requireNonNull(subjectId, "subjectId is required");
        long ttlMillis = positiveMillis(ttl);
        if (maximumConnections < 1) {
            throw new IllegalArgumentException("maximumConnections must be positive");
        }
        String token = UUID.randomUUID().toString();
        try {
            Long admitted = commands().eval(ACQUIRE, ScriptOutputType.INTEGER,
                    new String[] { key(kind, subjectId) }, token, Long.toString(ttlMillis),
                    Integer.toString(maximumConnections));
            if (admitted == null || admitted != 1L) {
                return Optional.empty();
            }
            return Optional.of(new QaPorts.StreamLease(kind, subjectId, token,
                    Instant.now().plus(ttl)));
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable(failure);
        }
    }

    @Override
    public boolean renew(QaPorts.StreamLeaseKind kind, UUID subjectId, String token, Duration ttl) {
        Objects.requireNonNull(kind, "kind is required");
        Objects.requireNonNull(subjectId, "subjectId is required");
        if (token == null || token.isBlank()) {
            return false;
        }
        long ttlMillis = positiveMillis(ttl);
        try {
            Long renewed = commands().eval(RENEW, ScriptOutputType.INTEGER,
                    new String[] { key(kind, subjectId) }, token, Long.toString(ttlMillis));
            return renewed != null && renewed == 1L;
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable(failure);
        }
    }

    @Override
    public boolean renewAll(List<QaPorts.StreamLease> leases, Duration ttl) {
        if (leases == null || leases.isEmpty()) {
            return true;
        }
        long ttlMillis = positiveMillis(ttl);
        List<QaPorts.StreamLease> snapshot = List.copyOf(leases);
        String[] keys = new String[snapshot.size()];
        String[] args = new String[snapshot.size() + 1];
        args[0] = Long.toString(ttlMillis);
        for (int index = 0; index < snapshot.size(); index++) {
            QaPorts.StreamLease lease = snapshot.get(index);
            if (lease == null || lease.kind() == null || lease.subjectId() == null
                    || lease.token() == null || lease.token().isBlank()) {
                throw new IllegalArgumentException("lease is invalid");
            }
            keys[index] = key(lease.kind(), lease.subjectId());
            args[index + 1] = lease.token();
        }
        try {
            Long renewed = commands().eval(RENEW_ALL, ScriptOutputType.INTEGER, keys, args);
            return renewed != null && renewed == 1L;
        } catch (StreamException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable(failure);
        }
    }

    @Override
    public void release(QaPorts.StreamLeaseKind kind, UUID subjectId, String token) {
        if (kind == null || subjectId == null || token == null || token.isBlank()) {
            return;
        }
        try {
            String key = key(kind, subjectId);
            RedisCommands<String, String> commands = commands();
            commands.zrem(key, token);
            Long remaining = commands.zcard(key);
            if (remaining != null && remaining == 0L) {
                commands.del(key);
            }
        } catch (RuntimeException ignored) {
            // The lease TTL bounds orphaned entries.
        }
    }

    private RedisCommands<String, String> commands() {
        RedisCommands<String, String> commands = connection.sync();
        if (commands == null) {
            throw unavailable(null);
        }
        return commands;
    }

    private String key(QaPorts.StreamLeaseKind kind, UUID subjectId) {
        if (kind == QaPorts.StreamLeaseKind.USER) {
            return namespace + ":{qa:sse:" + subjectId + "}:connections";
        }
        return namespace + ":{qa:sse:" + kind.name().toLowerCase(Locale.ROOT) + ":" + subjectId
                + "}:connections";
    }

    private static StreamException unavailable(Throwable cause) {
        return cause == null
                ? new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                        "SSE connection lease store is unavailable")
                : new StreamException(StreamException.Code.LEASE_UNAVAILABLE,
                        "SSE connection lease store is unavailable", cause);
    }

    private static long positiveMillis(Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        return Math.max(1L, ttl.toMillis());
    }
}
