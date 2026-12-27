package io.github.iy88.project2.runtime;

import org.springframework.core.env.Environment;

public record DatabasePoolSettings(
        int maxSize,
        int minIdle,
        long connectionTimeoutMs,
        long maxLifetimeMs,
        long leakDetectionThresholdMs) {

    public static final String MAX_SIZE_KEY = "DATABASE_POOL_MAX_SIZE";
    public static final String MIN_IDLE_KEY = "DATABASE_POOL_MIN_IDLE";
    public static final String CONNECTION_TIMEOUT_MS_KEY = "DATABASE_POOL_CONNECTION_TIMEOUT_MS";
    public static final String MAX_LIFETIME_MS_KEY = "DATABASE_POOL_MAX_LIFETIME_MS";
    public static final String LEAK_DETECTION_THRESHOLD_MS_KEY = "DATABASE_POOL_LEAK_DETECTION_THRESHOLD_MS";

    private static final String SSE_READS_KEY = "QA_SSE_MAX_CONCURRENT_READS";
    // One ordinary HTTP request and one emergency operation must still be able to borrow.
    private static final int API_RESERVED_CONNECTIONS = 2;

    public DatabasePoolSettings {
        if (maxSize < 1) {
            throw new IllegalArgumentException(MAX_SIZE_KEY + " must be positive");
        }
        if (minIdle < 0 || minIdle > maxSize) {
            throw new IllegalArgumentException(MIN_IDLE_KEY + " must be between 0 and " + MAX_SIZE_KEY);
        }
        if (connectionTimeoutMs < 250L) {
            throw new IllegalArgumentException(CONNECTION_TIMEOUT_MS_KEY + " must be at least 250 milliseconds");
        }
        if (maxLifetimeMs != 0L && maxLifetimeMs < 30_000L) {
            throw new IllegalArgumentException(MAX_LIFETIME_MS_KEY + " must be zero or at least 30000 milliseconds");
        }
        if (leakDetectionThresholdMs < 0L) {
            throw new IllegalArgumentException(LEAK_DETECTION_THRESHOLD_MS_KEY + " must not be negative");
        }
    }

    public static DatabasePoolSettings from(Environment environment) {
        AppRole role = AppRole.require(environment.getRequiredProperty(AppRole.PROPERTY));
        int maximum = integer(environment, role.name() + "_" + MAX_SIZE_KEY);
        if ((role == AppRole.SCHEDULER && maximum < 4) || (role == AppRole.WORKER && maximum < 2)) {
            throw new IllegalArgumentException("Database pool cannot serve the configured runtime role");
        }
        var settings = new DatabasePoolSettings(
                maximum,
                integer(environment, MIN_IDLE_KEY),
                longValue(environment, CONNECTION_TIMEOUT_MS_KEY),
                longValue(environment, MAX_LIFETIME_MS_KEY),
                longValue(environment, LEAK_DETECTION_THRESHOLD_MS_KEY));
        if (role == AppRole.API) {
            int reads = sseConcurrentReads(environment);
            if (reads < 1 || reads > maximum - API_RESERVED_CONNECTIONS) {
                throw new IllegalArgumentException(SSE_READS_KEY
                        + " must be positive and leave at least two API database connections available");
            }
        }
        return settings;
    }

    public static int sseConcurrentReads(Environment environment) {
        return integer(environment, SSE_READS_KEY);
    }

    private static int integer(Environment environment, String key) {
        String raw = environment.getRequiredProperty(key);
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }

    private static long longValue(Environment environment, String key) {
        String raw = environment.getRequiredProperty(key);
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }
}
