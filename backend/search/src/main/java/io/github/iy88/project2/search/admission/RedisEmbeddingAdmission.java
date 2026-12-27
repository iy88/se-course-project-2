package io.github.iy88.project2.search.admission;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One atomic Redis script owns the shared provider window, in-flight slot, and continuity barrier. */
public final class RedisEmbeddingAdmission implements EmbeddingAdmissionPort {
    private static final Logger LOG = LoggerFactory.getLogger(RedisEmbeddingAdmission.class);
    private static final String SCRIPT = """
            local budget = KEYS[1]
            local inflight = KEYS[2]
            local continuity = KEYS[3]
            local permit = ARGV[1]
            local unitsArg = ARGV[2]
            local units = tonumber(unitsArg)
            local maxRequests = tonumber(ARGV[3])
            local maxUnits = tonumber(ARGV[4])
            local maxInflight = tonumber(ARGV[5])
            """ + RedisAdmissionContinuity.check(RedisAdmissionContinuity.Kind.EMBEDDING) + """
            if ARGV[9] == 'verify' then
              local score = tonumber(redis.call('ZSCORE', inflight, permit))
              local sendBefore = tonumber(ARGV[10])
              if score and score == sendBefore + timeoutMs and sendBefore > now then
                return {1, 0, 0, 0}
              end
              return {6, 0, 0, 0}
            end
            if inflightType == 'zset' then
              redis.call('ZREMRANGEBYSCORE', inflight, '-inf', now)
              local prunedCard = redis.call('ZCARD', inflight)
              local highest = redis.call('ZRANGE', inflight, -1, -1, 'WITHSCORES')
              local prunedUntil = 0
              if highest[2] then
                prunedUntil = tonumber(highest[2])
              end
              redis.call('HSET', continuity, 'activeCount', asInt(prunedCard),
                  'activeUntil', asInt(prunedUntil))
              activeCount = prunedCard
              activeUntil = prunedUntil
            end
            local active = redis.call('ZSCORE', inflight, permit)
            if active then
              local expires = tonumber(active)
              if expires ~= nil and expires > now then
                local sendBefore = expires - timeoutMs
                return {1, sendBefore - sendWindowMs, sendBefore, expires}
              end
            end

            local minute = math.floor(now / windowMs)
            local windowEnd = (minute + 1) * windowMs
            local budgetExpireAt = windowEnd + windowMs
            local requests = 0
            local used = 0
            local currentMinute = false
            if budgetType == 'hash' then
              currentMinute = redis.call('HGET', budget, 'minute')
            end
            if currentMinute == tostring(minute) then
              requests = tonumber(redis.call('HGET', budget, 'requests'))
              used = tonumber(redis.call('HGET', budget, 'units'))
            else
              redis.call('HSET', budget, 'minute', tostring(minute), 'requests', '0', 'units', '0')
              redis.call('PEXPIREAT', budget, asInt(budgetExpireAt))
              redis.call('HSET', continuity, 'budgetUntil', asInt(budgetExpireAt))
            end

            if requests + 1 > maxRequests then
              return {2, windowEnd, 0, 0}
            end
            if used + units > maxUnits then
              return {4, windowEnd, 0, 0}
            end
            local inFlight = redis.call('ZCARD', inflight)
            if inFlight >= maxInflight then
              local earliest = redis.call('ZRANGE', inflight, 0, 0, 'WITHSCORES')
              local retryAt = now + sendWindowMs
              if earliest[2] then
                retryAt = tonumber(earliest[2])
              end
              return {3, retryAt, 0, 0}
            end

            redis.call('HINCRBY', budget, 'requests', 1)
            redis.call('HINCRBY', budget, 'units', unitsArg)
            redis.call('PEXPIREAT', budget, asInt(budgetExpireAt))
            redis.call('HSET', continuity, 'budgetUntil', asInt(budgetExpireAt))
            local sendBefore = now + sendWindowMs
            local expires = sendBefore + timeoutMs
            redis.call('ZADD', inflight, asInt(expires), permit)
            local pttl = redis.call('PTTL', inflight)
            local existingExpireAt = 0
            if pttl and pttl > 0 then
              existingExpireAt = now + pttl
            end
            local card = redis.call('ZCARD', inflight)
            local highest = redis.call('ZRANGE', inflight, -1, -1, 'WITHSCORES')
            local maxExpiry = expires
            if highest[2] then
              local top = tonumber(highest[2])
              if top ~= nil and top > maxExpiry then
                maxExpiry = top
              end
            end
            local inflightExpireAt = maxExpiry + windowMs
            if existingExpireAt > inflightExpireAt then
              inflightExpireAt = existingExpireAt
            end
            redis.call('PEXPIREAT', inflight, asInt(inflightExpireAt))
            redis.call('HSET', continuity, 'quarantineUntil', '0',
                'inflightUntil', asInt(inflightExpireAt),
                'activeCount', asInt(card),
                'activeUntil', asInt(maxExpiry))
            return {1, now, sendBefore, expires}
            """;
    private static final String RELEASE_SCRIPT = """
            local inflight = KEYS[1]
            local continuity = KEYS[2]
            local permit = ARGV[1]
            local function keyType(key)
              local value = redis.call('TYPE', key)
              if type(value) == 'table' then
                return value.ok
              end
              return value
            end
            local function nonNegativeInteger(value)
              if value == nil or value == false then
                return nil
              end
              local parsed = tonumber(value)
              if parsed == nil or parsed < 0 or parsed ~= math.floor(parsed) then
                return nil
              end
              return parsed
            end
            if keyType(inflight) ~= 'zset' then
              return 0
            end
            local canUpdate = false
            if keyType(continuity) == 'hash' then
              local state = redis.call('HMGET', continuity, 'version', 'activeCount', 'activeUntil')
              local count = nonNegativeInteger(state[2])
              local activeUntil = nonNegativeInteger(state[3])
              if state[1] == '1' and count ~= nil and activeUntil ~= nil
                  and count == redis.call('ZCARD', inflight) then
                canUpdate = true
              end
            end
            redis.call('ZREM', inflight, permit)
            if not canUpdate then
              return 0
            end
            local remaining = redis.call('ZCARD', inflight)
            local highest = redis.call('ZRANGE', inflight, -1, -1, 'WITHSCORES')
            local activeUntil = 0
            if highest[2] then
              activeUntil = tonumber(highest[2])
            end
            redis.call('HSET', continuity, 'activeCount', string.format('%.0f', remaining),
                'activeUntil', string.format('%.0f', activeUntil))
            return 1
            """;
    private final RedisCommands<String, String> redis;
    private final String budgetKey;
    private final String inflightKey;
    private final String continuityKey;
    private final EmbeddingAdmissionSettings settings;

    public RedisEmbeddingAdmission(RedisCommands<String, String> redis, String namespace,
            EmbeddingAdmissionSettings settings) {
        this.redis = Objects.requireNonNull(redis);
        this.settings = Objects.requireNonNull(settings);
        String prefix = namespace + ":{embedding:" + settings.quotaGroup() + "}";
        budgetKey = prefix + ":budget";
        inflightKey = prefix + ":inflight";
        continuityKey = prefix + ":continuity";
    }

    public void initialize(RedisAdmissionContinuity.Bootstrap bootstrap) {
        bootstrap.initialize(RedisAdmissionContinuity.Kind.EMBEDDING,
                fresh -> RedisAdmissionContinuity.prepare(redis, SCRIPT,
                        new String[] {budgetKey, inflightKey, continuityKey}, settings.callTimeoutMillis(),
                        settings.sendWindowMillis(), fresh));
    }

    @Override
    public Admission acquire(UUID attemptId, long inputUnits) {
        if (attemptId == null || inputUnits < 1) {
            throw new IllegalArgumentException("Embedding admission input is invalid");
        }
        try {
            List<?> result = redis.eval(SCRIPT, ScriptOutputType.MULTI,
                    new String[] {budgetKey, inflightKey, continuityKey},
                    attemptId.toString(), Long.toString(inputUnits),
                    Integer.toString(settings.requestsPerMinute()),
                    Long.toString(settings.inputUnitsPerMinute()),
                    Integer.toString(settings.maxInFlight()),
                    Integer.toString(settings.callTimeoutMillis()), "", Integer.toString(settings.sendWindowMillis()));
            if (result == null || result.size() < 4) {
                return unavailable();
            }
            long code = number(result.get(0));
            long first = number(result.get(1));
            return switch ((int) code) {
                case 1 -> new Allocated(attemptId, Instant.ofEpochMilli(first),
                        Instant.ofEpochMilli(number(result.get(2))),
                        Instant.ofEpochMilli(number(result.get(3))));
                case 2 -> new Denied(Reason.REQUEST_BUDGET, Instant.ofEpochMilli(first));
                case 3 -> new Denied(Reason.IN_FLIGHT, Instant.ofEpochMilli(first));
                case 4 -> new Denied(Reason.INPUT_BUDGET, Instant.ofEpochMilli(first));
                case 5 -> new Denied(Reason.UNAVAILABLE, Instant.ofEpochMilli(first));
                case 6 -> unavailable();
                default -> unavailable();
            };
        } catch (RuntimeException unavailable) {
            return unavailable();
        }
    }

    @Override
    public boolean verify(Allocated permit) {
        try {
            List<?> result = redis.eval(SCRIPT, ScriptOutputType.MULTI,
                    new String[] {budgetKey, inflightKey, continuityKey}, permit.permitId().toString(),
                    "0", "0", "0", "0", Integer.toString(settings.callTimeoutMillis()), "",
                    Integer.toString(settings.sendWindowMillis()), "verify",
                    Long.toString(permit.sendBefore().toEpochMilli()));
            return result != null && result.size() == 4 && number(result.getFirst()) == 1;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static Denied unavailable() {
        return new Denied(Reason.UNAVAILABLE, Instant.now().plusSeconds(1));
    }

    @Override
    public void release(UUID permitId) {
        if (permitId == null) {
            return;
        }
        try {
            redis.eval(RELEASE_SCRIPT, ScriptOutputType.INTEGER,
                    new String[] {inflightKey, continuityKey}, permitId.toString());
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

    String continuityKey() {
        return continuityKey;
    }

    private static long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }
}
