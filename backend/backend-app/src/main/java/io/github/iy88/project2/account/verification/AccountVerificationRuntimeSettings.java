package io.github.iy88.project2.account.verification;

import org.springframework.core.env.Environment;

/** Tunable background-mail batch and consumer resources. */
public record AccountVerificationRuntimeSettings(int publishBatch, int consumerConcurrency, int consumerPrefetch) {
    public AccountVerificationRuntimeSettings {
        requireRange("ACCOUNT_MQ_PUBLISH_BATCH", publishBatch, 100);
        requireRange("ACCOUNT_MQ_CONSUMER_CONCURRENCY", consumerConcurrency, 64);
        requireRange("ACCOUNT_MQ_CONSUMER_PREFETCH", consumerPrefetch, 64);
    }

    public static AccountVerificationRuntimeSettings defaults() {
        return new AccountVerificationRuntimeSettings(10, 2, 2);
    }

    public static AccountVerificationRuntimeSettings from(Environment environment) {
        return new AccountVerificationRuntimeSettings(
                integer(environment, "ACCOUNT_MQ_PUBLISH_BATCH", 10),
                integer(environment, "ACCOUNT_MQ_CONSUMER_CONCURRENCY", 2),
                integer(environment, "ACCOUNT_MQ_CONSUMER_PREFETCH", 2));
    }

    private static int integer(Environment environment, String key, int fallback) {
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
