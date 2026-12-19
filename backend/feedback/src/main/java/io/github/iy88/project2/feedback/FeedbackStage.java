package io.github.iy88.project2.feedback;

import java.util.Locale;
import java.util.Optional;

/** Lifecycle stage of one feedback record. */
public enum FeedbackStage {
    PENDING("pending"),
    IN_PROGRESS("in_progress"),
    REPLIED("replied");

    private final String wireValue;

    FeedbackStage(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static Optional<FeedbackStage> fromWire(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.toLowerCase(Locale.ROOT);
        for (FeedbackStage candidate : values()) {
            if (candidate.wireValue.equals(normalized)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}
