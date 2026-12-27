package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Admission and recovery use the same provider/model key on every worker.
 * Redis server time owns the windows. Only reranking has a request budget.
 */
public final class RedisModelProviderLimiter implements ModelProviderLimiter {
    private static final Logger LOG = LoggerFactory.getLogger(RedisModelProviderLimiter.class);
    private final RedisCommands<String, String> redis;
    private final String namespace;
    private final String quotaGroup;
    private final Map<String, Limits> groupLimits;
    private final long callTimeoutMillis;
    private final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
    private final Map<String, String> permitGroups = new ConcurrentHashMap<>();

    private sealed interface Limits permits Generation, Rerank {
        String model();
        long tokensPerMinute();
        int maxInFlight();
        int sendWindowMillis();
    }

    record Generation(String model, long tokensPerMinute, int maxInFlight, int sendWindowMillis) implements Limits {
        Generation {
            validate(model, tokensPerMinute, maxInFlight, sendWindowMillis);
        }
    }

    record Rerank(String model, int requestsPerMinute, long tokensPerMinute, int maxInFlight,
            int sendWindowMillis) implements Limits {
        Rerank {
            validate(model, tokensPerMinute, maxInFlight, sendWindowMillis);
            if (requestsPerMinute < 1) {
                throw new IllegalArgumentException("RERANK_REQUESTS_PER_MINUTE must be positive");
            }
        }

        long resumeDelayMillis() {
            return (Math.min(maxInFlight, 4) - 1) * 60_000L / requestsPerMinute;
        }
    }

    private static void validate(String model, long tokensPerMinute, int maxInFlight, int sendWindowMillis) {
        if (sendWindowMillis < 1) {
            throw new IllegalArgumentException("Model send window must be positive");
        }
        if (model == null || model.isBlank() || tokensPerMinute < 1 || maxInFlight < 1) {
            throw new IllegalArgumentException("Each model requires a name, positive TPM and positive in-flight limit");
        }
    }

    RedisModelProviderLimiter(RedisCommands<String, String> redis, String namespace, String quotaGroup,
            String provider, Generation generation, Rerank rerank, long callTimeoutMillis) {
        this.redis = Objects.requireNonNull(redis);
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("Redis namespace is required");
        }
        if (quotaGroup == null || !quotaGroup.matches("[a-z0-9_.-]{1,64}")) {
            throw new IllegalArgumentException("Model quota group is invalid");
        }
        if (callTimeoutMillis < 1) {
            throw new IllegalArgumentException("Model provider limits must be positive");
        }
        this.namespace = namespace;
        this.quotaGroup = quotaGroup;
        this.callTimeoutMillis = callTimeoutMillis;
        String generationGroup = effectiveGroup(provider, generation.model());
        String rerankGroup = effectiveGroup(provider, rerank.model());
        if (generationGroup.equals(rerankGroup)) {
            throw new IllegalArgumentException("Generation and reranking require distinct provider models");
        }
        groupLimits = Map.of(generationGroup, generation, rerankGroup, rerank);
    }

    void initialize(RedisAdmissionContinuity.Bootstrap bootstrap) {
        groupLimits.forEach((group, limits) -> {
            Keys keys = keysForGroup(group);
            var kind = limits instanceof Rerank ? RedisAdmissionContinuity.Kind.RERANK
                    : RedisAdmissionContinuity.Kind.GENERATION;
            bootstrap.initialize(kind, fresh -> RedisAdmissionContinuity.prepare(redis, acquireScript(limits),
                    new String[] {keys.budgetKey(), keys.inflightKey(), keys.continuityKey()},
                    callTimeoutMillis, limits.sendWindowMillis(), fresh));
        });
    }

    private static String acquireScript(Limits limits) {
        return limits instanceof Rerank ? RedisModelPermitScripts.ACQUIRE_RERANK
                : RedisModelPermitScripts.ACQUIRE_GENERATION;
    }

    private Limits limitsFor(PermitRequest request) {
        if (!quotaGroup.equals(request.quotaGroup())) {
            return null;
        }
        Limits limits = groupLimits.get(effectiveGroup(request.provider(), request.model()));
        return switch (request.purpose()) {
            case QA_PLAN, QA_GENERATION, QA_TITLE ->
                    request.operation() == ModelUsagePort.Operation.GENERATION && limits instanceof Generation
                            ? limits : null;
            case QA_RERANK ->
                    request.operation() == ModelUsagePort.Operation.RERANK && limits instanceof Rerank
                            ? limits : null;
            default -> null;
        };
    }

    @Override
    public Decision acquire(PermitRequest request) {
        return acquire(request, false);
    }

    /** One waiter per active delivery, outside any database transaction or provider permit. */
    @Override
    public Decision acquireWhenReady(PermitRequest request) {
        Objects.requireNonNull(request, "request");
        String purpose = request.purpose().name();
        Limits limits = limitsFor(request);
        if (limits == null) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        if (request.estimatedTokens() > limits.tokensPerMinute()) {
            count(purpose + ".denied.TOKEN_LIMIT", 1);
            return new Denied(DenialReason.TOKEN_LIMIT, null);
        }
        long start = System.nanoTime();
        long stop = start + TimeUnit.SECONDS.toNanos(60);
        var reasons = EnumSet.noneOf(DenialReason.class);
        boolean granted = false;
        try {
            while (true) {
                if (Thread.currentThread().isInterrupted() || System.nanoTime() - stop >= 0
                        || !Instant.now().isBefore(request.deadline())) {
                    return unavailable();
                }
                Decision decision = acquire(request, true);
                if (decision instanceof Permit) {
                    granted = true;
                    count(purpose + ".granted", 1);
                    count(purpose + ".estimated_tokens", Math.max(1L, request.estimatedTokens()));
                    return decision;
                }
                Denied denied = (Denied) decision;
                if (denied.reason() == DenialReason.UNAVAILABLE) {
                    count(purpose + ".denied.UNAVAILABLE", 1);
                    return denied;
                }
                reasons.add(denied.reason());
                long sleep = retryDelayMillis(denied, stop, request.deadline());
                if (sleep == 0) {
                    count(purpose + ".denied." + denied.reason(), 1);
                    return denied;
                }
                Thread.sleep(sleep);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unavailable();
        } finally {
            if (!reasons.isEmpty()) {
                count(purpose + ".waited", 1);
                count(purpose + ".wait_ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                for (var reason : reasons) {
                    count(purpose + ".wait." + reason, 1);
                }
                if (!granted) {
                    leaveQueue(request);
                }
            }
        }
    }

    private static long retryDelayMillis(Denied denied, long stop, Instant deadline) {
        Instant now = Instant.now();
        long remaining = Math.min(TimeUnit.NANOSECONDS.toMillis(stop - System.nanoTime()),
                Duration.between(now, deadline).toMillis());
        // Only in-flight slots and token reservations can be freed before the given retry time.
        if (denied.reason() == DenialReason.IN_FLIGHT || denied.reason() == DenialReason.TOKEN_LIMIT) {
            return remaining > 80 ? 80 : 0;
        }
        long next = Duration.between(now, denied.retryAt()).toMillis();
        return Math.max(next, 5) < remaining ? Math.clamp(next, 5, 750) : 0;
    }

    private void leaveQueue(PermitRequest request) {
        var keys = keysForGroup(effectiveGroup(request.provider(), request.model()));
        String id = request.callId().toString();
        try {
            redis.eval(RedisModelPermitScripts.LEAVE, ScriptOutputType.INTEGER,
                    new String[] {keys.lane(request.purpose() == ModelUsagePort.Purpose.QA_TITLE),
                            keys.leases()}, id);
        } catch (RuntimeException unavailable) {
            // Interrupted and dead workers also lose their place through expiry.
            LOG.debug("Admission waiter will expire");
        }
    }

    private void count(String key, long count) {
        counters.computeIfAbsent(key, ignored -> new LongAdder()).add(count);
    }

    /** Only bounded purpose and outcome labels, never request identities or provider keys. */
    public Map<String, Long> admissionCounters() {
        Map<String, Long> snapshot = new HashMap<>();
        counters.forEach((key, counter) -> snapshot.put(key, counter.sum()));
        return Map.copyOf(snapshot);
    }

    private Decision acquire(PermitRequest request, boolean queued) {
        Objects.requireNonNull(request, "request");
        Limits limits = limitsFor(request);
        if (limits == null) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        String effectiveGroup = effectiveGroup(request.provider(), request.model());
        String callIdRef = request.callId().toString();
        String previousGroup = permitGroups.get(callIdRef);
        if (previousGroup != null && !previousGroup.equals(effectiveGroup)) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        Keys keys = keysForGroup(effectiveGroup);
        long tokens = Math.max(1L, request.estimatedTokens());
        try {
            String[] args = {callIdRef, Long.toString(tokens), queued ? request.purpose().name() : "",
                    Long.toString(limits.tokensPerMinute()), Integer.toString(limits.maxInFlight()),
                    Long.toString(callTimeoutMillis), "", Integer.toString(limits.sendWindowMillis())};
            if (limits instanceof Rerank rerank) {
                args = java.util.Arrays.copyOf(args, 9);
                args[8] = Integer.toString(rerank.requestsPerMinute());
            }
            List<?> result = redis.eval(acquireScript(limits), ScriptOutputType.MULTI, keys.admission(queued), args);
            return admissionDecision(request, effectiveGroup, result);
        } catch (RuntimeException unavailable) {
            return unavailable();
        }
    }

    private Decision admissionDecision(PermitRequest request, String effectiveGroup, List<?> result) {
        if (result == null || result.size() < 4) {
            return unavailable();
        }
        long code = number(result.get(0));
        long first = number(result.get(1));
        return switch ((int) code) {
            case 1 -> {
                Permit permit = Permit.of(request.callId(), effectiveGroup, Instant.ofEpochMilli(first),
                        Instant.ofEpochMilli(number(result.get(2))),
                        Instant.ofEpochMilli(number(result.get(3))));
                permitGroups.put(permit.permitRef(), effectiveGroup);
                yield permit;
            }
            case 2 -> new Denied(DenialReason.REQUEST_LIMIT, Instant.ofEpochMilli(first));
            case 3 -> new Denied(DenialReason.IN_FLIGHT, Instant.ofEpochMilli(first));
            case 4 -> new Denied(DenialReason.TOKEN_LIMIT, Instant.ofEpochMilli(first));
            case 5 -> new Denied(DenialReason.UNAVAILABLE, Instant.ofEpochMilli(first));
            case 7 -> new Denied(DenialReason.WAITING_TURN, Instant.ofEpochMilli(first));
            case 8 -> new Denied(DenialReason.PACING, Instant.ofEpochMilli(first));
            case 9 -> new Denied(DenialReason.PROVIDER_BACKOFF, Instant.ofEpochMilli(first));
            default -> unavailable();
        };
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
        if (permit == null || !groupLimits.containsKey(permit.quotaGroup())) {
            return false;
        }
        Keys keys = keysForGroup(permit.quotaGroup());
        try {
            Long verified = redis.eval(RedisModelPermitScripts.VERIFY, ScriptOutputType.INTEGER,
                    new String[] {keys.inflightKey(), keys.continuityKey(), keys.budgetKey()}, permit.permitRef(),
                    Long.toString(callTimeoutMillis), operation, Long.toString(permit.sendBefore().toEpochMilli()));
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
        release(permit, null, false);
    }

    @Override
    public void release(Permit permit, Long actualTokens, boolean throttled) {
        if (permit == null) {
            return;
        }
        if (!groupLimits.containsKey(permit.quotaGroup())) {
            return;
        }
        permitGroups.remove(permit.permitRef());
        releaseInGroup(permit.quotaGroup(), permit.permitRef(), actualTokens, throttled);
    }

    private void releaseFromKnownGroup(String permitRef) {
        for (String effectiveGroup : groupLimits.keySet()) {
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
        releaseInGroup(effectiveGroup, permitRef, null, false);
    }

    private void releaseInGroup(String effectiveGroup, String permitRef, Long actualTokens, boolean throttled) {
        Keys keys = keysForGroup(effectiveGroup);
        Limits limits = groupLimits.get(effectiveGroup);
        String[] args = {permitRef, actualTokens == null ? "" : actualTokens.toString(), throttled ? "throttled" : ""};
        String script = RedisModelPermitScripts.RELEASE_GENERATION;
        if (limits instanceof Rerank rerank) {
            script = RedisModelPermitScripts.RELEASE_RERANK;
            args = java.util.Arrays.copyOf(args, 4);
            args[3] = Long.toString(rerank.resumeDelayMillis());
        }
        try {
            Long adjustment = redis.eval(script, ScriptOutputType.INTEGER,
                    new String[] {keys.inflightKey(), keys.continuityKey(), keys.budgetKey(), keys.estimates()}, args);
            if (adjustment != null && adjustment != 0) {
                count("tokens.reconciled", 1);
                count("tokens.difference", adjustment);
            }
            if (throttled) {
                count("provider.throttled", 1);
            }
        } catch (RuntimeException unavailable) {
            LOG.debug("Model provider permit release was not confirmed; the permit expires by TTL");
        }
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

    private record Keys(String budgetKey, String inflightKey, String continuityKey) {
        String lane(boolean title) {
            return budgetKey + (title ? ":titles" : ":foreground");
        }

        String leases() {
            return budgetKey + ":waiters";
        }

        String estimates() {
            return budgetKey + ":estimates";
        }

        String[] admission(boolean queued) {
            return queued
                    ? new String[] {budgetKey, inflightKey, continuityKey, lane(false), lane(true), leases(), estimates()}
                    : new String[] {budgetKey, inflightKey, continuityKey};
        }
    }
}
