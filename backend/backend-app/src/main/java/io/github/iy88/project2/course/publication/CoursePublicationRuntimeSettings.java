package io.github.iy88.project2.course.publication;

import java.time.Duration;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySourcesPropertyResolver;

/** Tunable publisher and receipt-recovery limits for course publication work. */
public record CoursePublicationRuntimeSettings(int publishBatch, int publishConfirmTimeoutMs,
        int publishScanIntervalMs, int receiptBatch, int receiptScanIntervalMs) {
    public CoursePublicationRuntimeSettings {
        requireRange("COURSE_MQ_PUBLISH_BATCH", publishBatch, 100);
        requireRange("COURSE_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", publishConfirmTimeoutMs, 60_000);
        requireRange("COURSE_MQ_PUBLISH_SCAN_INTERVAL_MS", publishScanIntervalMs, 3_600_000);
        requireRange("COURSE_RECEIPT_BATCH", receiptBatch, 100);
        requireRange("COURSE_RECEIPT_SCAN_INTERVAL_MS", receiptScanIntervalMs, 3_600_000);
    }

    public static CoursePublicationRuntimeSettings defaults() {
        return from(new PropertySourcesPropertyResolver(new MutablePropertySources()));
    }

    public static CoursePublicationRuntimeSettings from(PropertyResolver environment) {
        return new CoursePublicationRuntimeSettings(
                integer(environment, "COURSE_MQ_PUBLISH_BATCH", 10),
                integer(environment, "COURSE_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3_000),
                integer(environment, "COURSE_MQ_PUBLISH_SCAN_INTERVAL_MS", 1_000),
                integer(environment, "COURSE_RECEIPT_BATCH", 20),
                integer(environment, "COURSE_RECEIPT_SCAN_INTERVAL_MS", 1_000));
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
