package io.github.iy88.project2.search.admission;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One atomic Redis script owns the shared provider window and in-flight slot. */
public final class RedisEmbeddingAdmission implements EmbeddingAdmissionPort {
    private static final Logger LOG = LoggerFactory.getLogger(RedisEmbeddingAdmission.class);
    private static final String SCRIPT = """
            local budget = KEYS[1]
            local inflight = KEYS[2]
            local permit = ARGV[1]
            local units = tonumber(ARGV[2])
            local maxRequests = tonumber(ARGV[3])
            local maxUnits = tonumber(ARGV[4])
            local maxInflight = tonumber(ARGV[5])
            local timeoutMs = tonumber(ARGV[6])
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local minute = math.floor(now / 60000)
            redis.call('ZREMRANGEBYSCORE', inflight, '-inf', now)
            local active = redis.call('ZSCORE', inflight, permit)
            if active and tonumber(active) > now then
              local expires = tonumber(active)
              local sendBefore = expires - timeoutMs
              return {1, expires - timeoutMs - 1000, sendBefore, expires}
            end
            if redis.call('HGET', budget, 'minute') ~= tostring(minute) then
              redis.call('HSET', budget, 'minute', minute, 'requests', 0, 'units', 0)
            end
            local requests = tonumber(redis.call('HGET', budget, 'requests') or '0')
            local used = tonumber(redis.call('HGET', budget, 'units') or '0')
            local inFlight = redis.call('ZCARD', inflight)
            local retryAt = (minute + 1) * 60000
            if requests + 1 > maxRequests then
              return {2, retryAt, 0, 0}
            end
            if used + units > maxUnits then
              return {4, retryAt, 0, 0}
            end
            if inFlight >= maxInflight then
              local next = redis.call('ZRANGE', inflight, 0, 0, 'WITHSCORES')
              local earliest = now + 1000
              if next[2] then earliest = tonumber(next[2]) end
              return {3, earliest, 0, 0}
            end
            redis.call('HINCRBY', budget, 'requests', 1)
            redis.call('HINCRBY', budget, 'units', units)
            local ttl = 120 - math.floor((now % 60000) / 1000)
            if ttl < 1 then ttl = 1 end
            redis.call('EXPIRE', budget, ttl)
            local sendBefore = now + 1000
            local expires = sendBefore + timeoutMs
            redis.call('ZADD', inflight, expires, permit)
            redis.call('EXPIRE', inflight, math.ceil((expires - now) / 1000) + 60)
            return {1, now, sendBefore, expires}
            """;
    private final RedisCommands<String, String> redis;
    private final String budgetKey;
    private final String inflightKey;
    private final EmbeddingAdmissionSettings settings;
    private volatile String runId;
    private volatile Instant unavailableUntil = Instant.EPOCH;
    private volatile Instant lastContinuityCheck = Instant.EPOCH;

    public RedisEmbeddingAdmission(RedisCommands<String, String> redis, String namespace,
            EmbeddingAdmissionSettings settings) {
        this.redis = Objects.requireNonNull(redis);
        this.settings = Objects.requireNonNull(settings);
        String prefix = namespace + ":{embedding:" + settings.quotaGroup() + "}";
        budgetKey = prefix + ":budget";
        inflightKey = prefix + ":inflight";
    }

    @Override
    public Admission acquire(UUID attemptId, long inputUnits) {
        if (attemptId == null || inputUnits < 1) {
            throw new IllegalArgumentException("Embedding admission input is invalid");
        }
        Admission continuity = continuity();
        if (continuity != null) {
            return continuity;
        }
        try {
            List<?> result = redis.eval(SCRIPT, ScriptOutputType.MULTI,
                    new String[] {budgetKey, inflightKey}, attemptId.toString(), Long.toString(inputUnits),
                    Integer.toString(settings.requestsPerMinute()),
                    Long.toString(settings.inputUnitsPerMinute()),
                    Integer.toString(settings.maxInFlight()),
                    Integer.toString(settings.callTimeoutMillis()));
            if (result == null || result.size() < 4) {
                return new Denied(Reason.UNAVAILABLE, Instant.now());
            }
            long code = number(result.get(0));
            if (code == 1) {
                return new Allocated(attemptId, Instant.ofEpochMilli(number(result.get(1))),
                        Instant.ofEpochMilli(number(result.get(2))),
                        Instant.ofEpochMilli(number(result.get(3))));
            }
            Reason reason = switch ((int) code) {
                case 2 -> Reason.REQUEST_BUDGET;
                case 4 -> Reason.INPUT_BUDGET;
                default -> Reason.IN_FLIGHT;
            };
            return new Denied(reason, Instant.ofEpochMilli(number(result.get(1))));
        } catch (RuntimeException unavailable) {
            return new Denied(Reason.UNAVAILABLE, Instant.now());
        }
    }

    private Admission continuity() {
        Instant now = Instant.now();
        if (now.isBefore(unavailableUntil)) {
            return new Denied(Reason.UNAVAILABLE, unavailableUntil);
        }
        if (now.isBefore(lastContinuityCheck.plusSeconds(1))) {
            return null;
        }
        lastContinuityCheck = now;
        try {
            String info = redis.info("server");
            String current = runId(info);
            if (current == null) {
                unavailableUntil = now.plusSeconds(1);
                return new Denied(Reason.UNAVAILABLE, unavailableUntil);
            }
            if (runId != null && !runId.equals(current)) {
                runId = current;
                unavailableUntil = now.plusSeconds(60 + (settings.callTimeoutMillis() + 999) / 1000);
                return new Denied(Reason.UNAVAILABLE, unavailableUntil);
            }
            runId = current;
            return null;
        } catch (RuntimeException unavailable) {
            unavailableUntil = now.plusSeconds(1);
            return new Denied(Reason.UNAVAILABLE, unavailableUntil);
        }
    }

    private static String runId(String info) {
        for (String line : info.split("\r?\n")) {
            if (line.startsWith("run_id:")) {
                String value = line.substring("run_id:".length()).trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    @Override
    public void release(UUID permitId) {
        if (permitId == null) {
            return;
        }
        try {
            redis.zrem(inflightKey, permitId.toString());
        } catch (RuntimeException unavailable) {
            LOG.debug("Embedding admission release was not confirmed; the permit expires by TTL");
        }
    }

    String budgetKey() {
        return budgetKey;
    }

    String inflightKey() {
        return inflightKey;
    }

    private static long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }
}
