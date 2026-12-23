package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.model.ModelProviderLimiter;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared Redis provider admission with request/token windows, in-flight slots and the I02
 * continuity guard. Redis server TIME is authoritative so workers cannot drift across instances.
 */
public final class RedisModelProviderLimiter implements ModelProviderLimiter {
    private static final Logger LOG = LoggerFactory.getLogger(RedisModelProviderLimiter.class);
    private static final String SCRIPT = """
            local budget = KEYS[1]
            local inflight = KEYS[2]
            local continuity = KEYS[3]
            local permit = ARGV[1]
            local tokensArg = ARGV[2]
            local maxRequests = tonumber(ARGV[3])
            local maxTokens = tonumber(ARGV[4])
            local maxInflight = tonumber(ARGV[5])
            local timeoutMs = tonumber(ARGV[6])
            local windowMs = 60000
            local sendWindowMs = 1000
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local info = redis.call('INFO', 'server')
            local runId = string.match(info, 'run_id:([%x]+)')
            if not runId then
              return {6, 0, 0, 0}
            end

            local function asInt(value)
              return string.format('%.0f', value)
            end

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

            local function resetBarrier()
              local quarantineUntil = now + windowMs + sendWindowMs + timeoutMs
              redis.call('DEL', budget, inflight, continuity)
              redis.call('HSET', continuity,
                  'version', '1',
                  'runId', runId,
                  'quarantineUntil', asInt(quarantineUntil),
                  'budgetUntil', '0',
                  'inflightUntil', '0',
                  'activeCount', '0',
                  'activeUntil', '0')
              return {5, quarantineUntil, 0, 0}
            end

            local continuityType = keyType(continuity)
            if continuityType ~= 'hash' then
              return resetBarrier()
            end
            local state = redis.call('HMGET', continuity,
                'version', 'runId', 'quarantineUntil', 'budgetUntil', 'inflightUntil',
                'activeCount', 'activeUntil')
            if state[1] ~= '1' or state[2] ~= runId then
              return resetBarrier()
            end
            local quarantineUntil = nonNegativeInteger(state[3])
            local budgetUntil = nonNegativeInteger(state[4])
            local inflightUntil = nonNegativeInteger(state[5])
            local activeCount = nonNegativeInteger(state[6])
            local activeUntil = nonNegativeInteger(state[7])
            if quarantineUntil == nil or budgetUntil == nil or inflightUntil == nil
                or activeCount == nil or activeUntil == nil then
              return resetBarrier()
            end
            if quarantineUntil > now then
              return {5, quarantineUntil, 0, 0}
            end

            local budgetType = keyType(budget)
            local inflightType = keyType(inflight)
            if budgetUntil > now then
              if budgetType ~= 'hash' then
                return resetBarrier()
              end
              local fields = redis.call('HMGET', budget, 'minute', 'requests', 'tokens')
              if nonNegativeInteger(fields[1]) == nil or nonNegativeInteger(fields[2]) == nil
                  or nonNegativeInteger(fields[3]) == nil then
                return resetBarrier()
              end
              if redis.call('PTTL', budget) <= 0 then
                return resetBarrier()
              end
            elseif budgetType ~= 'none' then
              return resetBarrier()
            end
            if inflightType == 'zset' then
              if inflightUntil <= now or redis.call('PTTL', inflight) <= 0 then
                return resetBarrier()
              end
              local card = redis.call('ZCARD', inflight)
              local highest = redis.call('ZRANGE', inflight, -1, -1, 'WITHSCORES')
              local top = 0
              if highest[2] then
                top = tonumber(highest[2])
                if top == nil then
                  return resetBarrier()
                end
              end
              if card ~= activeCount or top ~= activeUntil then
                return resetBarrier()
              end
            elseif inflightType == 'none' then
              if activeUntil > now then
                return resetBarrier()
              end
            else
              return resetBarrier()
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
              used = tonumber(redis.call('HGET', budget, 'tokens'))
            else
              redis.call('HSET', budget, 'minute', tostring(minute), 'requests', '0', 'tokens', '0')
              redis.call('PEXPIREAT', budget, asInt(budgetExpireAt))
              redis.call('HSET', continuity, 'budgetUntil', asInt(budgetExpireAt))
            end

            if requests + 1 > maxRequests then
              return {2, windowEnd, 0, 0}
            end
            if used + tonumber(tokensArg) > maxTokens then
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
            redis.call('HINCRBY', budget, 'tokens', tokensArg)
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
    private static final String VERIFY_SCRIPT = """
            local inflight = KEYS[1]
            local continuity = KEYS[2]
            local permit = ARGV[1]
            local timeoutMs = tonumber(ARGV[2])
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local info = redis.call('INFO', 'server')
            local runId = string.match(info, 'run_id:([%x]+)')
            if not runId then
              return 0
            end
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
            if keyType(continuity) ~= 'hash' or keyType(inflight) ~= 'zset' then
              return 0
            end
            if redis.call('PTTL', inflight) <= 0 then
              return 0
            end
            local state = redis.call('HMGET', continuity,
                'version', 'runId', 'quarantineUntil', 'activeCount', 'activeUntil')
            if state[1] ~= '1' or state[2] ~= runId then
              return 0
            end
            local quarantineUntil = nonNegativeInteger(state[3])
            local activeCount = nonNegativeInteger(state[4])
            local activeUntil = nonNegativeInteger(state[5])
            if quarantineUntil == nil or activeCount == nil or activeUntil == nil then
              return 0
            end
            if quarantineUntil > now then
              return 0
            end
            local score = redis.call('ZSCORE', inflight, permit)
            if not score then
              return 0
            end
            local expires = tonumber(score)
            if expires == nil or expires <= now then
              return 0
            end
            local renewing = ARGV[3] == 'renew'
            if not renewing and expires - timeoutMs <= now then
              return 0
            end
            if redis.call('ZCARD', inflight) ~= activeCount then
              return 0
            end
            local highest = redis.call('ZRANGE', inflight, -1, -1, 'WITHSCORES')
            local top = 0
            if highest[2] then
              top = tonumber(highest[2])
              if top == nil then
                return 0
              end
            end
            if top ~= activeUntil then
              return 0
            end
            if renewing and now + timeoutMs > expires then
              -- A refreshed score minus timeoutMs is never in the future: dispatch stays closed.
              local renewed = now + timeoutMs
              local newTop = math.max(top, renewed)
              redis.call('ZADD', inflight, 'XX', renewed, permit)
              redis.call('PEXPIREAT', inflight, newTop + 60000)
              redis.call('HSET', continuity, 'activeUntil', string.format('%.0f', newTop),
                  'inflightUntil', string.format('%.0f', newTop + 60000))
            end
            return 1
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
    private final String namespace;
    private final String quotaGroup;
    private final int requestsPerMinute;
    private final long tokensPerMinute;
    private final int maxInFlight;
    private final long callTimeoutMillis;
    private final Map<String, String> permitGroups = new ConcurrentHashMap<>();
    private final Set<String> knownGroups = ConcurrentHashMap.newKeySet();

    public RedisModelProviderLimiter(RedisCommands<String, String> redis, String namespace, String quotaGroup,
            int requestsPerMinute, long tokensPerMinute, int maxInFlight, long callTimeoutMillis) {
        this.redis = Objects.requireNonNull(redis);
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("Redis namespace is required");
        }
        if (quotaGroup == null || !quotaGroup.matches("[a-z0-9_.-]{1,64}")) {
            throw new IllegalArgumentException("Model quota group is invalid");
        }
        if (requestsPerMinute < 1 || tokensPerMinute < 1 || maxInFlight < 1 || callTimeoutMillis < 1) {
            throw new IllegalArgumentException("Model provider limits must be positive");
        }
        this.namespace = namespace;
        this.quotaGroup = quotaGroup;
        this.requestsPerMinute = requestsPerMinute;
        this.tokensPerMinute = tokensPerMinute;
        this.maxInFlight = maxInFlight;
        this.callTimeoutMillis = callTimeoutMillis;
    }

    @Override
    public Decision acquire(PermitRequest request) {
        Objects.requireNonNull(request, "request");
        if (!quotaGroup.equals(request.quotaGroup())) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        String effectiveGroup = effectiveGroup(request.provider(), request.model());
        String callIdRef = request.callId().toString();
        String previousGroup = permitGroups.get(callIdRef);
        if (previousGroup != null && !previousGroup.equals(effectiveGroup)) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        Keys keys = keysForGroup(effectiveGroup);
        knownGroups.add(effectiveGroup);
        long tokens = Math.max(1L, request.estimatedTokens());
        try {
            List<?> result = redis.eval(SCRIPT, ScriptOutputType.MULTI,
                    new String[] {keys.budgetKey(), keys.inflightKey(), keys.continuityKey()},
                    callIdRef, Long.toString(tokens),
                    Integer.toString(requestsPerMinute), Long.toString(tokensPerMinute),
                    Integer.toString(maxInFlight), Long.toString(callTimeoutMillis));
            if (result == null || result.size() < 4) {
                return unavailable();
            }
            long code = number(result.get(0));
            long first = number(result.get(1));
            return switch ((int) code) {
                case 1 -> {
                    permitGroups.put(callIdRef, effectiveGroup);
                    yield Permit.of(request.callId(), effectiveGroup, Instant.ofEpochMilli(first),
                            Instant.ofEpochMilli(number(result.get(2))),
                            Instant.ofEpochMilli(number(result.get(3))));
                }
                case 2 -> new Denied(DenialReason.REQUEST_LIMIT, Instant.ofEpochMilli(first));
                case 3 -> new Denied(DenialReason.IN_FLIGHT, Instant.ofEpochMilli(first));
                case 4 -> new Denied(DenialReason.TOKEN_LIMIT, Instant.ofEpochMilli(first));
                case 5 -> new Denied(DenialReason.UNAVAILABLE, Instant.ofEpochMilli(first));
                default -> unavailable();
            };
        } catch (RuntimeException unavailable) {
            return unavailable();
        }
    }

    @Override
    public boolean verify(Permit permit, Instant now) {
        return now != null && checkPermit(permit, "verify");
    }

    @Override
    public boolean renew(Permit permit) {
        return checkPermit(permit, "renew");
    }

    private boolean checkPermit(Permit permit, String operation) {
        if (permit == null || !isOwnedGroup(permit.quotaGroup())) {
            return false;
        }
        knownGroups.add(permit.quotaGroup());
        Keys keys = keysForGroup(permit.quotaGroup());
        try {
            Long verified = redis.eval(VERIFY_SCRIPT, ScriptOutputType.INTEGER,
                    new String[] {keys.inflightKey(), keys.continuityKey()}, permit.permitRef(),
                    Long.toString(callTimeoutMillis), operation);
            return verified != null && verified == 1L;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    @Override
    public void release(String permitRef) {
        if (permitRef == null) {
            return;
        }
        String effectiveGroup = permitGroups.remove(permitRef);
        if (effectiveGroup == null) {
            releaseFromKnownGroup(permitRef);
            return;
        }
        releaseInGroup(effectiveGroup, permitRef);
    }

    @Override
    public void release(Permit permit) {
        if (permit == null) {
            return;
        }
        if (!isOwnedGroup(permit.quotaGroup())) {
            release(permit.permitRef());
            return;
        }
        knownGroups.add(permit.quotaGroup());
        permitGroups.remove(permit.permitRef());
        releaseInGroup(permit.quotaGroup(), permit.permitRef());
    }

    private void releaseFromKnownGroup(String permitRef) {
        for (String effectiveGroup : knownGroups) {
            Keys keys = keysForGroup(effectiveGroup);
            try {
                if (redis.zscore(keys.inflightKey(), permitRef) != null) {
                    releaseInGroup(effectiveGroup, permitRef);
                    return;
                }
            } catch (RuntimeException unavailable) {
                LOG.debug("Model provider permit release was not confirmed; the permit expires by TTL");
                return;
            }
        }
    }

    private void releaseInGroup(String effectiveGroup, String permitRef) {
        Keys keys = keysForGroup(effectiveGroup);
        try {
            redis.eval(RELEASE_SCRIPT, ScriptOutputType.INTEGER,
                    new String[] {keys.inflightKey(), keys.continuityKey()}, permitRef);
        } catch (RuntimeException unavailable) {
            LOG.debug("Model provider permit release was not confirmed; the permit expires by TTL");
        }
    }

    String budgetKey() {
        return keysForGroup(quotaGroup).budgetKey();
    }

    String inflightKey() {
        return keysForGroup(quotaGroup).inflightKey();
    }

    String continuityKey() {
        return keysForGroup(quotaGroup).continuityKey();
    }

    String budgetKey(String provider, String model) {
        return keysForGroup(effectiveGroup(provider, model)).budgetKey();
    }

    String inflightKey(String provider, String model) {
        return keysForGroup(effectiveGroup(provider, model)).inflightKey();
    }

    String continuityKey(String provider, String model) {
        return keysForGroup(effectiveGroup(provider, model)).continuityKey();
    }

    String effectiveQuotaGroup(String provider, String model) {
        return effectiveGroup(provider, model);
    }

    private String effectiveGroup(String provider, String model) {
        return quotaGroup + "." + token(provider) + "." + token(model);
    }

    private boolean isOwnedGroup(String value) {
        return value != null && value.startsWith(quotaGroup + ".")
                && value.matches("[A-Za-z0-9_.-]+");
    }

    private Keys keysForGroup(String effectiveGroup) {
        String prefix = namespace + ":{model:" + effectiveGroup + "}";
        return new Keys(prefix + ":budget", prefix + ":inflight", prefix + ":continuity");
    }

    private static String token(String raw) {
        String safe = raw.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safe.equals(raw)) {
            return safe;
        }
        return safe + "-" + Integer.toUnsignedString(raw.hashCode(), 16);
    }

    private static Denied unavailable() {
        return new Denied(DenialReason.UNAVAILABLE, Instant.now().plusSeconds(1));
    }

    private static long number(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private record Keys(String budgetKey, String inflightKey, String continuityKey) { }
}
