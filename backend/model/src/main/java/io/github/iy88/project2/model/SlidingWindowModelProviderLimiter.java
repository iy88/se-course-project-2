package io.github.iy88.project2.model;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * Process-local sliding-window limiter with deterministic clock input for single-instance tests.
 * Each provider/model pair has its own bucket so draining one model never consumes another model.
 * Deployments use the shared Redis limiter with the same routing key convention.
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
    private final Map<String, GroupState> groups = new HashMap<>();
    private final Map<String, String> permitGroups = new HashMap<>();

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
        if (!quotaGroup.equals(request.quotaGroup())) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        String effectiveGroup = effectiveGroup(request.provider(), request.model());
        String permitRef = request.callId().toString();
        String existingGroup = permitGroups.get(permitRef);
        if (existingGroup != null && !existingGroup.equals(effectiveGroup)) {
            return new Denied(DenialReason.UNAVAILABLE, null);
        }
        GroupState group = groups.computeIfAbsent(effectiveGroup, key -> new GroupState());
        prune(effectiveGroup, group, now);
        Active existing = group.active.get(permitRef);
        if (existing != null && existing.permit().expiresAt().isAfter(now)) {
            return existing.permit();
        }
        if (group.active.size() >= maxInFlight) {
            Instant retryAt = group.active.values().stream()
                    .map(activePermit -> activePermit.permit().expiresAt())
                    .min(Instant::compareTo).orElse(now);
            return new Denied(DenialReason.IN_FLIGHT, retryAt);
        }
        long usedTokens = group.window.stream().mapToLong(Entry::tokens).sum();
        long requested = Math.max(1L, request.estimatedTokens());
        Instant windowEnd = group.window.isEmpty() ? now.plus(WINDOW)
                : group.window.peekFirst().at().plus(WINDOW);
        if (group.window.size() >= requestsPerMinute) {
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
        group.window.addLast(new Entry(now, requested));
        var permit = Permit.of(request.callId(), effectiveGroup, now, sendBefore, expiresAt);
        group.active.put(permitRef, new Active(permit));
        permitGroups.put(permitRef, effectiveGroup);
        return permit;
    }

    @Override
    public synchronized boolean verify(Permit permit, Instant now) {
        if (permit == null || now == null || !isOwnedGroup(permit.quotaGroup())) {
            return false;
        }
        GroupState group = groups.get(permit.quotaGroup());
        if (group == null) {
            return false;
        }
        Active activePermit = group.active.get(permit.permitRef());
        return activePermit != null && activePermit.permit().equals(permit)
                && now.isBefore(permit.sendBefore()) && now.isBefore(permit.expiresAt());
    }

    @Override
    public synchronized boolean renew(Permit permit) {
        GroupState group = groups.get(permit.quotaGroup());
        Active active = group == null ? null : group.active.get(permit.permitRef());
        Instant now = clock.instant();
        if (active == null || !active.permit().grantedAt().equals(permit.grantedAt())
                || !now.isBefore(active.permit().expiresAt())) {
            return false;
        }
        Instant until = now.plus(callTimeout);
        if (until.isAfter(active.permit().expiresAt())) {
            group.active.put(permit.permitRef(), new Active(new Permit(permit.permitRef(), permit.quotaGroup(),
                    permit.grantedAt(), permit.sendBefore(), until)));
        }
        return true;
    }

    @Override
    public synchronized void release(String permitRef) {
        if (permitRef == null) {
            return;
        }
        String groupKey = permitGroups.remove(permitRef);
        if (groupKey == null) {
            return;
        }
        GroupState group = groups.get(groupKey);
        if (group != null) {
            group.active.remove(permitRef);
        }
    }

    @Override
    public synchronized void release(Permit permit) {
        if (permit == null) {
            return;
        }
        if (isOwnedGroup(permit.quotaGroup())) {
            permitGroups.remove(permit.permitRef(), permit.quotaGroup());
            GroupState group = groups.get(permit.quotaGroup());
            if (group != null) {
                group.active.remove(permit.permitRef());
            }
            return;
        }
        release(permit.permitRef());
    }

    public synchronized int activeCount() {
        return groups.values().stream().mapToInt(group -> group.active.size()).sum();
    }

    private void prune(String groupKey, GroupState group, Instant now) {
        Instant cutoff = now.minus(WINDOW);
        while (!group.window.isEmpty() && !group.window.peekFirst().at().isAfter(cutoff)) {
            group.window.removeFirst();
        }
        Iterator<Map.Entry<String, Active>> activeEntries = group.active.entrySet().iterator();
        while (activeEntries.hasNext()) {
            Map.Entry<String, Active> entry = activeEntries.next();
            if (!entry.getValue().permit().expiresAt().isAfter(now)) {
                permitGroups.remove(entry.getKey(), groupKey);
                activeEntries.remove();
            }
        }
    }

    private String effectiveGroup(String provider, String model) {
        return quotaGroup + "." + token(provider) + "." + token(model);
    }

    private boolean isOwnedGroup(String value) {
        return value != null && value.startsWith(quotaGroup + ".")
                && value.matches("[A-Za-z0-9_.-]+");
    }

    private static String token(String raw) {
        String safe = raw.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (safe.equals(raw)) {
            return safe;
        }
        return safe + "-" + Integer.toUnsignedString(raw.hashCode(), 16);
    }

    private record Entry(Instant at, long tokens) { }

    private record Active(Permit permit) { }

    private static final class GroupState {
        private final Deque<Entry> window = new ArrayDeque<>();
        private final Map<String, Active> active = new HashMap<>();
    }
}
