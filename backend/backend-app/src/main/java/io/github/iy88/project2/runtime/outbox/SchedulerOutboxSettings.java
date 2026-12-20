package io.github.iy88.project2.runtime.outbox;

import java.time.Duration;
import java.util.Objects;
import org.springframework.core.env.PropertyResolver;

/** Bounded limits for the scheduler's unified outbox publisher and recovery path. */
public record SchedulerOutboxSettings(int publishBatchSize, int publishConfirmTimeoutMs, int recoveryIntervalMs) {
    public SchedulerOutboxSettings {
        requireRange("OUTBOX_PUBLISH_BATCH_SIZE", publishBatchSize, 1, 1000);
        requireRange("OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS", publishConfirmTimeoutMs, 1, 60_000);
        requireRange("OUTBOX_RECOVERY_INTERVAL_MS", recoveryIntervalMs, 0, 3_600_000);
    }

    public static SchedulerOutboxSettings defaults() {
        return new SchedulerOutboxSettings(20, 3_000, 3_000);
    }

    public static SchedulerOutboxSettings from(PropertyResolver environment) {
        Objects.requireNonNull(environment, "environment");
        return new SchedulerOutboxSettings(
                integer(environment, "OUTBOX_PUBLISH_BATCH_SIZE", 20),
                integer(environment, "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS", 3_000),
                integer(environment, "OUTBOX_RECOVERY_INTERVAL_MS", 3_000));
    }

    public Duration publishConfirmTimeout() {
        return Duration.ofMillis(publishConfirmTimeoutMs);
    }

    /** Zero disables the periodic fallback; LISTEN notifications and reconnect scans remain active. */
    public boolean periodicRecoveryEnabled() {
        return recoveryIntervalMs > 0;
    }

    private static int integer(PropertyResolver environment, String key, int fallback) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be an integer", invalid);
        }
    }

    private static void requireRange(String key, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(key + " must be from " + minimum + " to " + maximum);
        }
    }
}
