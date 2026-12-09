package io.github.iy88.project2.account.verification;

import java.time.Duration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySourcesPropertyResolver;

/** Tunable background-mail batch, consumer, publish, and cleanup resources. */
public record AccountVerificationRuntimeSettings(int publishBatch, int consumerConcurrency, int consumerPrefetch,
        int publishConfirmTimeoutMs, int publishScanIntervalMs, int cleanupIntervalMs) {
    public AccountVerificationRuntimeSettings {
        requireRange("ACCOUNT_MQ_PUBLISH_BATCH", publishBatch, 100);
        requireRange("ACCOUNT_MQ_CONSUMER_CONCURRENCY", consumerConcurrency, 64);
        requireRange("ACCOUNT_MQ_CONSUMER_PREFETCH", consumerPrefetch, 64);
        requireRange("ACCOUNT_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", publishConfirmTimeoutMs, 60_000);
        requireRange("ACCOUNT_MQ_PUBLISH_SCAN_INTERVAL_MS", publishScanIntervalMs, 3_600_000);
        requireRange("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", cleanupIntervalMs, 3_600_000);
    }

    public static AccountVerificationRuntimeSettings defaults() {
        return from(new PropertySourcesPropertyResolver(new MutablePropertySources()));
    }

    public static AccountVerificationRuntimeSettings from(PropertyResolver environment) {
        return new AccountVerificationRuntimeSettings(
                integer(environment, "ACCOUNT_MQ_PUBLISH_BATCH", 10),
                integer(environment, "ACCOUNT_MQ_CONSUMER_CONCURRENCY", 2),
                integer(environment, "ACCOUNT_MQ_CONSUMER_PREFETCH", 2),
                integer(environment, "ACCOUNT_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3_000),
                integer(environment, "ACCOUNT_MQ_PUBLISH_SCAN_INTERVAL_MS", 1_000),
                integer(environment, "ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", 60_000));
    }

    public Duration publishConfirmTimeout() {
        return Duration.ofMillis(publishConfirmTimeoutMs);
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

    private static void requireRange(String key, int value, int maximum) {
        if (value < 1 || value > maximum) {
            throw new IllegalArgumentException(key + " must be from 1 to " + maximum);
        }
    }
}
