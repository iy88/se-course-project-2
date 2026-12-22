package io.github.iy88.project2.model;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Process-local sliding-window limiter with deterministic clock input for single-instance tests.
 * Deployments use a shared store adapter with the same admission contract.
 */
public final class SlidingWindowModelProviderLimiter implements ModelProviderLimiter {
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final Clock clock;
    private final String quotaGroup;
    private final int requestsPerMinute;
    private final long tokensPerMinute;
    private final int maxInFlight;
    private final Duration callTimeout;
    private final Duration sendWindow;
    private final Map<String, Active> active = new HashMap<>();
    private final Deque<Entry> window = new ArrayDeque<>();

    public SlidingWindowModelProviderLimiter(Clock clock, String quotaGroup, int requestsPerMinute,
            long tokensPerMinute, int maxInFlight, Duration callTimeout) {
        this(clock, quotaGroup, requestsPerMinute, tokensPerMinute, maxInFlight, callTimeout, Duration.ofSeconds(1));
    }

    public SlidingWindowModelProviderLimiter(Clock clock, String quotaGroup, int requestsPerMinute,
            long tokensPerMinute, int maxInFlight, Duration callTimeout, Duration sendWindow) {
        this.clock = Objects.requireNonNull(clock);
        if (quotaGroup == null || quotaGroup.isBlank()) {
            throw new IllegalArgumentException("Quota group is required");
        }
        if (requestsPerMinute < 1 || tokensPerMinute < 1 || maxInFlight < 1) {
            throw new IllegalArgumentException("Provider limits must be positive");
        }
        if (callTimeout == null || callTimeout.isNegative() || callTimeout.isZero()
                || sendWindow == null || sendWindow.isNegative() || sendWindow.isZero()) {
            throw new IllegalArgumentException("Provider permit durations must be positive");
        }
        this.quotaGroup = quotaGroup;
        this.requestsPerMinute = requestsPerMinute;
        this.tokensPerMinute = tokensPerMinute;
        this.maxInFlight = maxInFlight;
        this.callTimeout = callTimeout;
        this.sendWindow = sendWindow;
    }

    @Override
    public synchronized Decision acquire(PermitRequest request) {
        Instant now = clock.instant();
        prune(now);
        if (!quotaGroup.equals(request.quotaGroup())) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        String permitRef = request.callId().toString();
        Active existing = active.get(permitRef);
        if (existing != null && existing.permit().expiresAt().isAfter(now)) {
            return existing.permit();
        }
        if (active.size() >= maxInFlight) {
            Instant retryAt = active.values().stream().map(activePermit -> activePermit.permit().expiresAt())
                    .min(Instant::compareTo).orElse(now);
            return new Denied(DenialReason.IN_FLIGHT, retryAt);
        }
        long usedTokens = window.stream().mapToLong(Entry::tokens).sum();
        long requested = Math.max(1L, request.estimatedTokens());
        Instant windowEnd = window.isEmpty() ? now.plus(WINDOW) : window.peekFirst().at().plus(WINDOW);
        if (window.size() >= requestsPerMinute) {
            return new Denied(DenialReason.REQUEST_LIMIT, windowEnd);
        }
        if (usedTokens + requested > tokensPerMinute) {
            return new Denied(DenialReason.TOKEN_LIMIT, windowEnd);
        }
        Instant sendBefore = now.plus(sendWindow);
        Instant expiresAt = sendBefore.plus(callTimeout);
        if (!sendBefore.isBefore(request.deadline())) {
            sendBefore = request.deadline();
        }
        window.addLast(new Entry(now, requested));
        var permit = Permit.of(request.callId(), quotaGroup, now, sendBefore, expiresAt);
        active.put(permitRef, new Active(permit));
        return permit;
    }

    @Override
    public synchronized boolean verify(Permit permit, Instant now) {
        if (permit == null || now == null || !quotaGroup.equals(permit.quotaGroup())) {
            return false;
        }
        Active activePermit = active.get(permit.permitRef());
        return activePermit != null && activePermit.permit().equals(permit)
                && now.isBefore(permit.sendBefore()) && now.isBefore(permit.expiresAt());
    }

    @Override
    public synchronized void release(String permitRef) {
        if (permitRef != null) {
            active.remove(permitRef);
        }
    }

    public synchronized int activeCount() {
        return active.size();
    }

    private void prune(Instant now) {
        Instant cutoff = now.minus(WINDOW);
        while (!window.isEmpty() && !window.peekFirst().at().isAfter(cutoff)) {
            window.removeFirst();
        }
        active.values().removeIf(entry -> !entry.permit().expiresAt().isAfter(now));
    }

    private record Entry(Instant at, long tokens) { }

    private record Active(Permit permit) { }
}
