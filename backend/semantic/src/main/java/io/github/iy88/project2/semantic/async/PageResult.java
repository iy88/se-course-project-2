package io.github.iy88.project2.semantic.async;

import java.util.Objects;

public record PageResult(Outcome outcome, String checkpoint) {
    public enum Outcome {
        NEXT, COMPLETE, DISCARD, SOURCE_UNAVAILABLE
    }

    public PageResult {
        Objects.requireNonNull(outcome);
        if (outcome == Outcome.NEXT ? checkpoint == null || checkpoint.isBlank() : checkpoint != null) {
            throw new IllegalArgumentException("A continuation requires a checkpoint");
        }
    }

    public static PageResult next(String checkpoint) {
        return new PageResult(Outcome.NEXT, checkpoint);
    }

    public static PageResult complete() {
        return new PageResult(Outcome.COMPLETE, null);
    }

    public static PageResult unavailable() {
        return new PageResult(Outcome.SOURCE_UNAVAILABLE, null);
    }

    public static PageResult discard() {
        return new PageResult(Outcome.DISCARD, null);
    }
}
