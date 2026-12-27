package io.github.iy88.project2.search.admission;

import java.util.Objects;

public record EmbeddingAdmissionSettings(String quotaGroup, int requestsPerMinute,
        long inputUnitsPerMinute, int maxInFlight, int callTimeoutMillis, int sendWindowMillis) {
    public EmbeddingAdmissionSettings {
        Objects.requireNonNull(quotaGroup);
        if (!quotaGroup.matches("[a-z0-9_.-]{1,64}") || requestsPerMinute < 1
                || inputUnitsPerMinute < 1 || maxInFlight < 1 || callTimeoutMillis < 1
                || callTimeoutMillis > 60_000 || sendWindowMillis < 1) {
            throw new IllegalArgumentException("Embedding admission settings are invalid");
        }
    }
}
