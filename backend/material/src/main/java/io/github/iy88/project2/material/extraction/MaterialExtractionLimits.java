package io.github.iy88.project2.material.extraction;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Memory budgets for expanded Office entries and the extraction retry schedule.
 *
 * <p>The planned deadline is only recorded as {@code deadlineAt} on the extraction attempt. It
 * does not cancel threads or connections and does not interrupt the parser, so it is not an
 * execution guard.
 */
public record MaterialExtractionLimits(long zipEntryMaxBytes, long zipTotalMaxBytes,
        Duration plannedDeadline, List<Duration> retryDelays) {
    public MaterialExtractionLimits {
        if (zipEntryMaxBytes < 1 || zipTotalMaxBytes < zipEntryMaxBytes) {
            throw new IllegalArgumentException("ZIP limits must satisfy 0 < entry <= total.");
        }
        if (plannedDeadline.isZero() || plannedDeadline.isNegative()) {
            throw new IllegalArgumentException(
                    "MATERIAL_EXTRACTION_PLANNED_DEADLINE_SECONDS must be positive.");
        }
        retryDelays = List.copyOf(retryDelays);
        for (Duration delay : retryDelays) {
            if (delay.isZero() || delay.isNegative()) {
                throw new IllegalArgumentException("Retry delays must be positive.");
            }
        }
    }

    public static List<Duration> parseRetryDelays(String value) {
        if (value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(",", -1)).map(String::trim).map(Long::parseLong)
                .map(Duration::ofSeconds).toList();
    }
}
