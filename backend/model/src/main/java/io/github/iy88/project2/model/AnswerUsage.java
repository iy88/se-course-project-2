package io.github.iy88.project2.model;

import java.util.Objects;

/** Token usage aggregated from actual model attempts attributable to one answer version. */
public record AnswerUsage(Long inputTokens, Long outputTokens, Long cacheHitInputTokens,
        FieldStatus inputStatus, FieldStatus outputStatus, FieldStatus cacheHitStatus) {
    public enum FieldStatus { PENDING, KNOWN, PARTIAL, UNKNOWN }

    public AnswerUsage {
        Objects.requireNonNull(inputStatus, "inputStatus");
        Objects.requireNonNull(outputStatus, "outputStatus");
        Objects.requireNonNull(cacheHitStatus, "cacheHitStatus");
        requireConsistent(inputTokens, inputStatus, "inputTokens");
        requireConsistent(outputTokens, outputStatus, "outputTokens");
        requireConsistent(cacheHitInputTokens, cacheHitStatus, "cacheHitInputTokens");
    }

    public static AnswerUsage unknown() {
        return new AnswerUsage(null, null, null, FieldStatus.UNKNOWN, FieldStatus.UNKNOWN,
                FieldStatus.UNKNOWN);
    }

    public static AnswerUsage pending() {
        return new AnswerUsage(null, null, null, FieldStatus.PENDING, FieldStatus.PENDING,
                FieldStatus.PENDING);
    }

    private static void requireConsistent(Long value, FieldStatus status, String name) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
        boolean hasValue = status == FieldStatus.KNOWN || status == FieldStatus.PARTIAL;
        if (hasValue && value == null) {
            throw new IllegalArgumentException(name + " requires a value for " + status);
        }
        if (!hasValue && value != null) {
            throw new IllegalArgumentException(name + " must be null for " + status);
        }
    }
}
