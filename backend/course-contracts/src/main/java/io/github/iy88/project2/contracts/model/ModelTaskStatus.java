package io.github.iy88.project2.contracts.model;

import java.time.Instant;
import java.util.UUID;

/** Internal read projection for durable model task progress; no execution API is added. */
public record ModelTaskStatus(UUID taskId, String state, int total, int succeeded, int failed,
        int remaining, Instant nextRetryAt, String failureCode, long executionEpoch) {
    public ModelTaskStatus {
        if (taskId == null) {
            throw new IllegalArgumentException("A task status requires a task ID");
        }
        if (state == null || state.isBlank()) {
            throw new IllegalArgumentException("A task status requires a state");
        }
        if (total < 0 || succeeded < 0 || failed < 0 || remaining < 0
                || succeeded + failed > total || remaining > total
                || succeeded + failed + remaining != total) {
            throw new IllegalArgumentException("Task status counts are inconsistent");
        }
        if (executionEpoch < 0) {
            throw new IllegalArgumentException("Execution epoch must not be negative");
        }
    }

    public ModelTaskStatus(UUID taskId, String state, int total, int succeeded, int failed,
            int remaining, Instant nextRetryAt, String failureCode) {
        this(taskId, state, total, succeeded, failed, remaining, nextRetryAt, failureCode, 0L);
    }

    public ModelTaskStatus(String state, int total, int succeeded, int failed, int remaining,
            Instant nextRetryAt, String failureCode) {
        this(new UUID(0L, 0L), state, total, succeeded, failed, remaining, nextRetryAt, failureCode,
                0L);
    }

    public boolean terminal() {
        return "SUCCEEDED".equals(state) || "PARTIAL_FAILED".equals(state)
                || "FAILED".equals(state);
    }
}
