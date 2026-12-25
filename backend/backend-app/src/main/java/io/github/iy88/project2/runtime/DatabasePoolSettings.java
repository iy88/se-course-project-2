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

    public static final int DEFAULT_MAX_SIZE = 20;
    public static final int DEFAULT_MIN_IDLE = 3;
    public static final long DEFAULT_CONNECTION_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_MAX_LIFETIME_MS = 1_800_000L;
    public static final long DEFAULT_LEAK_DETECTION_THRESHOLD_MS = 0L;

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
        String role = environment.getProperty("APP_ROLE", "api");
        int roleDefault = switch (role) {
            case "api" -> 16;
            case "worker" -> 22;
            case "scheduler" -> 8;
            default -> DEFAULT_MAX_SIZE;
        };
        int maximum = integer(environment, role.toUpperCase(java.util.Locale.ROOT) + "_" + MAX_SIZE_KEY,
                integer(environment, MAX_SIZE_KEY, roleDefault));
        if (("scheduler".equals(role) && maximum < 4) || ("worker".equals(role) && maximum < 2)) {
            throw new IllegalArgumentException("Database pool cannot serve the configured runtime role");
        }
        var settings = new DatabasePoolSettings(
                maximum,
                integer(environment, MIN_IDLE_KEY, DEFAULT_MIN_IDLE),
                longValue(environment, CONNECTION_TIMEOUT_MS_KEY, DEFAULT_CONNECTION_TIMEOUT_MS),
                longValue(environment, MAX_LIFETIME_MS_KEY, DEFAULT_MAX_LIFETIME_MS),
                longValue(environment, LEAK_DETECTION_THRESHOLD_MS_KEY,
                        "scheduler".equals(role) ? 0 : DEFAULT_LEAK_DETECTION_THRESHOLD_MS));
        if ("api".equals(role)) {
            int reads = sseConcurrentReads(environment);
            if (reads < 1 || reads > maximum - API_RESERVED_CONNECTIONS) {
                throw new IllegalArgumentException(SSE_READS_KEY
                        + " must be positive and leave at least two API database connections available");
            }
        }
        return settings;
    }

    public static int sseConcurrentReads(Environment environment) {
        return integer(environment, SSE_READS_KEY, 2);
    }

    private static int integer(Environment environment, String key, int defaultValue) {
        String raw = environment.getProperty(key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }

    private static long longValue(Environment environment, String key, long defaultValue) {
        String raw = environment.getProperty(key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }
}
