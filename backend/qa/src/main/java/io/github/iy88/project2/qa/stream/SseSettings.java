package io.github.iy88.project2.qa.stream;

import java.time.Duration;

/** Bounded SSE subscription limits; defaults are for local configuration and can be overridden. */
public record SseSettings(Duration heartbeat, int maxPendingBytes, int catchupLimit,
        Duration fallbackCatchupInterval, int maxConcurrentReads) {
    public SseSettings(Duration heartbeat, int maxPendingBytes, int catchupLimit, Duration fallbackCatchupInterval) {
        this(heartbeat, maxPendingBytes, catchupLimit, fallbackCatchupInterval, 2);
    }

    public SseSettings {
        if (maxConcurrentReads < 1) {
            throw new IllegalArgumentException("maxConcurrentReads must be positive");
        }
        requirePositive(heartbeat, "heartbeat");
        requirePositive(fallbackCatchupInterval, "fallbackCatchupInterval");
        if (maxPendingBytes < 1) {
            throw new IllegalArgumentException("maxPendingBytes must be positive");
        }
        if (catchupLimit < 1 || catchupLimit > 1000) {
            throw new IllegalArgumentException("catchupLimit must be between 1 and 1000");
        }
    }

    public static SseSettings defaults() {
        return new SseSettings(Duration.ofSeconds(15), 256 * 1024, 200,
                Duration.ofSeconds(15));
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
