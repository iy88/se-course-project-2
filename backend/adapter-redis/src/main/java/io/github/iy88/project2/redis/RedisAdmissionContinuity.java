package io.github.iy88.project2.redis;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.List;
import java.util.function.Consumer;

/** Validate the fields each admission window actually stores. Startup never acquires a permit. */
public final class RedisAdmissionContinuity {
    public enum Kind { EMBEDDING, GENERATION, RERANK }

    @FunctionalInterface
    public interface Bootstrap {
        void initialize(Kind kind, Consumer<Boolean> prepare);
    }

    private RedisAdmissionContinuity() { }

    public static String check(Kind kind) {
        String fields = switch (kind) {
            case GENERATION -> "{'minute', 'tokens'}";
            case RERANK -> "{'minute', 'tokens', 'requests'}";
            case EMBEDDING -> "{'minute', 'units', 'requests'}";
        };
        return "local budgetFields = " + fields + "\n" + CHECK;
    }

    private static final String CHECK = """
            local timeoutMs = tonumber(ARGV[6])
            local startup = ARGV[7] ~= '' and ARGV[7]
            local windowMs = 60000
            local sendWindowMs = tonumber(ARGV[8])
            if not sendWindowMs or sendWindowMs < 1 or sendWindowMs ~= math.floor(sendWindowMs) then
              return {6, 0, 0, 0}
            end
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

            local function initializeContinuity(quarantineUntil)
              redis.call('HSET', continuity,
                  'version', '1',
                  'runId', runId,
                  'quarantineUntil', asInt(quarantineUntil),
                  'budgetUntil', '0',
                  'inflightUntil', '0',
                  'activeCount', '0',
                  'activeUntil', '0')
            end

            local function resetBarrier()
              local quarantineUntil = now + windowMs + sendWindowMs + timeoutMs
              redis.call('DEL', budget, inflight, continuity)
              initializeContinuity(quarantineUntil)
              return {5, quarantineUntil, 0, 0}
            end

            -- Only an unused database grant may authorize a completely empty group.
            if startup == 'fresh' and redis.call('EXISTS', budget, inflight, continuity) == 0 then
              initializeContinuity(0)
              return {0, 0, 0, 0}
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
              local fields = redis.call('HMGET', budget, unpack(budgetFields))
              for _, value in ipairs(fields) do
                if nonNegativeInteger(value) == nil then
                  return resetBarrier()
                end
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

            if startup then
              return {0, 0, 0, 0}
            end
            """;

    public static void prepare(RedisCommands<String, String> redis, String script, String[] keys,
            long leaseMillis, int sendWindowMillis, boolean fresh) {
        List<?> result = redis.eval(script, ScriptOutputType.MULTI, keys, "", "0", "0", "0", "0",
                Long.toString(leaseMillis), fresh ? "fresh" : "resume", Integer.toString(sendWindowMillis));
        if (result == null || result.size() != 4 || !(result.getFirst() instanceof Number code)
                || code.longValue() != 0 && code.longValue() != 5) {
            throw new IllegalStateException("Redis admission continuity unavailable");
        }
    }
}
