package io.github.iy88.project2.account.verification;

import org.springframework.core.env.PropertyResolver;

/** Tunable consumer and database cleanup resources for account verification. */
public record AccountVerificationRuntimeSettings(int consumerConcurrency, int consumerPrefetch,
        int cleanupIntervalMs) {
    public AccountVerificationRuntimeSettings {
        requireRange("ACCOUNT_MQ_CONSUMER_CONCURRENCY", consumerConcurrency, 64);
        requireRange("ACCOUNT_MQ_CONSUMER_PREFETCH", consumerPrefetch, 64);
        requireRange("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", cleanupIntervalMs, 3_600_000);
    }

    public static AccountVerificationRuntimeSettings from(PropertyResolver environment) {
        return new AccountVerificationRuntimeSettings(
                integer(environment, "ACCOUNT_MQ_CONSUMER_CONCURRENCY"),
                integer(environment, "ACCOUNT_MQ_CONSUMER_PREFETCH"),
                integer(environment, "ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS"));
    }

    private static int integer(PropertyResolver environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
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
