package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.github.iy88.project2.redis.RedisAdmissionContinuity.Kind;

/** Atomic operations on a single provider/model hash slot. Server TIME owns all admission windows. */
final class RedisModelPermitScripts {
    private RedisModelPermitScripts() { }

    // ARGV[3] is the queued purpose. Only reranking passes a request budget in ARGV[9].
    private static final String INPUT = """
            local budget = KEYS[1]
            local inflight = KEYS[2]
            local continuity = KEYS[3]
            local permit = ARGV[1]
            local tokensArg = ARGV[2]
            local maxTokens = tonumber(ARGV[4])
            local maxInflight = tonumber(ARGV[5])
            """;

    private static final String WINDOW = """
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
            local used = 0
            local currentMinute = false
            if budgetType == 'hash' then
              currentMinute = redis.call('HGET', budget, 'minute')
            end
            if currentMinute == tostring(minute) then
              used = tonumber(redis.call('HGET', budget, 'tokens'))
            else
              redis.call('HSET', budget, 'minute', tostring(minute), 'tokens', '0')
              redis.call('PEXPIREAT', budget, asInt(budgetExpireAt))
              redis.call('HSET', continuity, 'budgetUntil', asInt(budgetExpireAt))
            end

            """;

    private static final String QUEUE = """
            local blocked = tonumber(redis.call('HGET', budget, 'blockedUntil')) or 0
            local queued = ARGV[3] ~= ''
            local title = ARGV[3] == 'QA_TITLE'
            local foreground = tonumber(redis.call('HGET', budget, 'foreground')) or 0
            local primary, titles, leases = KEYS[4], KEYS[5], KEYS[6]
            if queued then
              -- Only active MQ consumers wait here. Dead workers lose their turn after three seconds.
              for _, id in ipairs(redis.call('ZRANGEBYSCORE', leases, '-inf', now)) do
                redis.call('ZREM', primary, id)
                redis.call('ZREM', titles, id)
                redis.call('ZREM', leases, id)
              end
              local lane = title and titles or primary
              redis.call('ZADD', lane, 'NX', tonumber(time[1]) * 1000000 + tonumber(time[2]), permit)
              redis.call('ZADD', leases, now + 3000, permit)
              redis.call('PEXPIRE', lane, 6000)
              redis.call('PEXPIRE', leases, 6000)
            end
            -- A shared cooldown may outlast a waiter's lease. Keep its original FIFO position.
            if blocked > now then
              return {9, blocked, 0, 0}
            end
            if queued then
              local function firstLive(queue)
                local first = redis.call('ZRANGE', queue, 0, 0)[1]
                while first and not redis.call('ZSCORE', leases, first) do
                  redis.call('ZREM', queue, first)
                  first = redis.call('ZRANGE', queue, 0, 0)[1]
                end
                return first
              end
              local front = firstLive(primary)
              local background = firstLive(titles)
              local lastTitle = redis.call('HGET', budget, 'titlePermit')
              if lastTitle and redis.call('ZSCORE', inflight, lastTitle) then
                background = nil
              end
              -- Weighted FIFO, work-conserving when either lane is empty.
              local takeTitle = background and (not front or foreground >= 3)
              local head = takeTitle and background or front
              if head ~= permit then
                return {7, now + 80, 0, 0}
              end
            end
            """;

    private static final String CHECK_CAPACITY = """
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

            """;

    private static final String GRANT = """
            if queued then
              redis.call('ZREM', title and KEYS[5] or KEYS[4], permit)
              redis.call('ZREM', KEYS[6], permit)
              -- The estimated amount is bound to this call and expires at the original window boundary.
              redis.call('HSET', KEYS[7], permit, tokensArg)
              redis.call('PEXPIREAT', KEYS[7], asInt(windowEnd))
              redis.call('HSET', budget, 'foreground', title and 0 or math.min(3, foreground + 1))
              if title then
                redis.call('HSET', budget, 'titlePermit', permit)
              end
            end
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

    static final String ACQUIRE_GENERATION = INPUT + RedisAdmissionContinuity.check(Kind.GENERATION)
            + WINDOW + QUEUE + CHECK_CAPACITY + GRANT;

    static final String ACQUIRE_RERANK = INPUT + RedisAdmissionContinuity.check(Kind.RERANK) + WINDOW + """
            if currentMinute ~= tostring(minute) then
              redis.call('HSET', budget, 'requests', '0')
            end
            """ + QUEUE + """
            local maxRequests = tonumber(ARGV[9])
            local interval = windowMs / maxRequests
            local nextAt = tonumber(redis.call('HGET', budget, 'nextAt')) or now
            if queued then
              local due = nextAt - (math.min(maxInflight, 4) - 1) * interval
              if due > now then
                return {8, math.ceil(due), 0, 0}
              end
            end
            if tonumber(redis.call('HGET', budget, 'requests')) + 1 > maxRequests then
              return {2, windowEnd, 0, 0}
            end
            """ + CHECK_CAPACITY + """
            if queued then
              redis.call('HSET', budget, 'nextAt', math.max(now, nextAt) + interval)
            end
            redis.call('HINCRBY', budget, 'requests', 1)
            """ + GRANT;

    static final String VERIFY = """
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
            if not renewing then
              -- A different worker can observe a throttle after this grant but before dispatch.
              local blocked = tonumber(redis.call('HGET', KEYS[3], 'blockedUntil')) or 0
              if expires - timeoutMs <= now or tonumber(ARGV[4]) <= now or blocked > now then
                return 0
              end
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

    private static final String RELEASE = """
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
            local removed = redis.call('ZREM', inflight, permit)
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
            local budget, estimates = KEYS[3], KEYS[4]
            if removed == 0 or keyType(budget) ~= 'hash' then
              return 0
            end
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
            local actual = nonNegativeInteger(ARGV[2])
            local difference = 0
            if actual and actual > 0 and keyType(estimates) == 'hash' then
              local reserved = nonNegativeInteger(redis.call('HGET', estimates, permit))
              local used = nonNegativeInteger(redis.call('HGET', budget, 'tokens'))
              local minute = nonNegativeInteger(redis.call('HGET', budget, 'minute'))
              if reserved and used and used >= reserved and minute == math.floor(now / 60000) then
                difference = reserved - actual
                redis.call('HINCRBY', budget, 'tokens', string.format('%.0f', -difference))
              end
            end
            if ARGV[3] == 'throttled' then
              -- Recover gradually after genuine provider throttling, independently of the local cap.
              local last = tonumber(redis.call('HGET', budget, 'lastThrottle')) or 0
              local delay = tonumber(redis.call('HGET', budget, 'throttleMs')) or 0
              delay = now - last < 60000 and math.min(15000, 2 * delay) or 1000
              local untilTime = now + delay
              redis.call('HSET', budget, 'lastThrottle', now, 'throttleMs', delay, 'blockedUntil', untilTime)
            end
            """;

    static final String RELEASE_GENERATION = RELEASE + "return difference";

    static final String RELEASE_RERANK = RELEASE + """
            if ARGV[3] == 'throttled' then
              -- Do not accumulate burst credit during a provider cooldown.
              local resume = tonumber(redis.call('HGET', budget, 'blockedUntil')) + tonumber(ARGV[4])
              if resume > (tonumber(redis.call('HGET', budget, 'nextAt')) or 0) then
                redis.call('HSET', budget, 'nextAt', resume)
              end
            end
            return difference
            """;

    static final String LEAVE = """
            redis.call('ZREM', KEYS[1], ARGV[1])
            return redis.call('ZREM', KEYS[2], ARGV[1])
            """;
}
