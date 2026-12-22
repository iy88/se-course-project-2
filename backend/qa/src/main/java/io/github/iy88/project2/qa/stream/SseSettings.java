package io.github.iy88.project2.qa.stream;

import java.time.Duration;

/** Bounded SSE subscription limits; defaults are for local configuration and can be overridden. */
public record SseSettings(Duration heartbeat, Duration leaseTtl, int maxConnectionsPerAccount,
        int maxPendingBytes, int catchupLimit, Duration fallbackCatchupInterval,
        int maxConnectionsPerSession, int maxConnectionsPerInstance) {
    public SseSettings(Duration heartbeat, Duration leaseTtl, int maxConnectionsPerAccount,
            int maxPendingBytes, int catchupLimit, Duration fallbackCatchupInterval) {
        this(heartbeat, leaseTtl, maxConnectionsPerAccount, maxPendingBytes, catchupLimit,
                fallbackCatchupInterval, maxConnectionsPerAccount,
                Math.max(16, maxConnectionsPerAccount * 16));
    }

    public SseSettings {
        requirePositive(heartbeat, "heartbeat");
        requirePositive(leaseTtl, "leaseTtl");
        requirePositive(fallbackCatchupInterval, "fallbackCatchupInterval");
        if (maxConnectionsPerAccount < 1) {
            throw new IllegalArgumentException("maxConnectionsPerAccount must be positive");
        }
        if (maxPendingBytes < 1) {
            throw new IllegalArgumentException("maxPendingBytes must be positive");
        }
        if (catchupLimit < 1 || catchupLimit > 1000) {
            throw new IllegalArgumentException("catchupLimit must be between 1 and 1000");
        }
        if (maxConnectionsPerSession < 1) {
            throw new IllegalArgumentException("maxConnectionsPerSession must be positive");
        }
        if (maxConnectionsPerInstance < 1) {
            throw new IllegalArgumentException("maxConnectionsPerInstance must be positive");
        }
    }

    public static SseSettings defaults() {
        return new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4, 256 * 1024, 200,
                Duration.ofSeconds(1));
    }

    public Duration leaseRenewalInterval() {
        Duration half = leaseTtl.dividedBy(2);
        return half.isZero() ? Duration.ofMillis(1) : half;
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
