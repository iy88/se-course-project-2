package io.github.iy88.project2.account.session;

import io.github.iy88.project2.core.security.session.SessionAccess;

import io.lettuce.core.RedisException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SessionRedis {
    private static final String RATE_LIMIT = """
            local wait = 0
            for i, key in ipairs(KEYS) do
                local count = tonumber(redis.call('GET', key) or '0')
                local ttl = redis.call('PTTL', key)
                if count >= tonumber(ARGV[i+1]) and ttl >= 0 then
                    wait = math.max(wait, ttl, 1)
                end
            end
            if wait > 0 then
                return wait
            end
            for _, key in ipairs(KEYS) do
                local count = redis.call('INCR', key)
                if count == 1 or redis.call('PTTL', key) < 0 then
                    redis.call('PEXPIRE', key, ARGV[1])
                end
            end
            return 0
            """;
    private static final String VERIFICATION_LIMIT = """
            local wait = 0
            for i, key in ipairs(KEYS) do
                local count = tonumber(redis.call('GET', key) or '0')
                local maximum = tonumber(ARGV[2*i-1])
                local ttl = redis.call('PTTL', key)
                if count >= maximum and ttl >= 0 then
                    wait = math.max(wait, ttl, 1)
                end
            end
            if wait > 0 then
                return wait
            end
            for i, key in ipairs(KEYS) do
                local count = redis.call('INCR', key)
                if count == 1 or redis.call('PTTL', key) < 0 then
                    redis.call('PEXPIRE', key, ARGV[2*i])
                end
            end
            return 0
            """;
    private static final String RENEW = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                redis.call('PSETEX', KEYS[1], ARGV[3], ARGV[2])
                return 1
            end
            return 0
            """;

    private final RedisCommands<String, String> commands;
    private final String prefix;

    public SessionRedis(StatefulRedisConnection<String, String> connection,
            @Value("${REDIS_NAMESPACE}") String namespace) {
        commands = connection.sync();
        prefix = namespace + ":account:";
    }

    public long limit(List<Quota> quotas, long windowMillis) {
        String[] keys = quotas.stream().map(quota -> prefix + "limit:" + quota.name()).toArray(String[]::new);
        String[] inputs = new String[quotas.size() + 1];
        inputs[0] = Long.toString(windowMillis);
        for (int index = 0; index < quotas.size(); index++) {
            inputs[index + 1] = Integer.toString(quotas.get(index).maximum());
        }
        try {
            Long delay = commands.eval(RATE_LIMIT, ScriptOutputType.INTEGER, keys, inputs);
            return Math.ceilDiv(delay, 1000);
        } catch (RedisException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    public long verificationLimit(List<TimedQuota> quotas) {
        String[] keys = quotas.stream().map(quota -> prefix + "limit:" + quota.name()).toArray(String[]::new);
        String[] inputs = new String[quotas.size() * 2];
        for (int index = 0; index < quotas.size(); index++) {
            inputs[index * 2] = Integer.toString(quotas.get(index).maximum());
            inputs[index * 2 + 1] = Long.toString(quotas.get(index).windowMillis());
        }
        try {
            Long delay = commands.eval(VERIFICATION_LIMIT, ScriptOutputType.INTEGER, keys, inputs);
            return Math.ceilDiv(delay, 1000);
        } catch (RedisException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    public Optional<Activity> read(String digest) {
        try {
            return Optional.ofNullable(commands.get(key(digest))).map(Activity::parse);
        } catch (RedisException | IllegalArgumentException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    public void write(String digest, Activity activity, long ttlMillis) {
        try {
            commands.set(key(digest), activity.encode(), SetArgs.Builder.px(ttlMillis));
        } catch (RedisException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    public boolean renew(String digest, Activity before, Activity after, long ttlMillis) {
        try {
            Long renewed = commands.eval(RENEW, ScriptOutputType.INTEGER, new String[] {key(digest)},
                    before.encode(), after.encode(), Long.toString(ttlMillis));
            return renewed == 1L;
        } catch (RedisException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    public void delete(String digest) {
        try {
            commands.del(key(digest));
        } catch (RedisException failure) {
            throw new SessionAccess.Unavailable(failure);
        }
    }

    private String key(String digest) {
        return prefix + "session:" + digest;
    }

    public record TimedQuota(String name, int maximum, long windowMillis) { }

    public record Quota(String name, int maximum) { }

    public record Activity(UUID sessionId, Instant lastActivity) {
        String encode() {
            return sessionId + "|" + lastActivity.toEpochMilli();
        }

        static Activity parse(String encoded) {
            String[] parts = encoded.split("\\|", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Invalid session projection");
            }
            return new Activity(UUID.fromString(parts[0]), Instant.ofEpochMilli(Long.parseLong(parts[1])));
        }
    }
}
