package io.github.iy88.project2.course.publication;

import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySourcesPropertyResolver;

/** Tunable receipt-recovery limits for course publication work. */
public record CoursePublicationRuntimeSettings(int receiptBatch) {
    public CoursePublicationRuntimeSettings {
        requireRange("COURSE_RECEIPT_BATCH", receiptBatch, 100);
    }

    public static CoursePublicationRuntimeSettings defaults() {
        return from(new PropertySourcesPropertyResolver(new MutablePropertySources()));
    }

    public static CoursePublicationRuntimeSettings from(PropertyResolver environment) {
        return new CoursePublicationRuntimeSettings(
                integer(environment, "COURSE_RECEIPT_BATCH", 40));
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
