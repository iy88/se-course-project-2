package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Durable model task with idempotent acceptance and monotonic execution generations. */
public record ModelTask(UUID id, String caller, UUID requestId, String businessRef,
        ModelUsagePort.Operation operation, String stage, String provider, String model, State state,
        Instant deadline, long dispatchNo, long executionEpoch, Instant executionDeadline, String resultRef,
        Instant createdAt, Instant endedAt, String payloadHash, List<Item> items) {

    public enum State { QUEUED, RUNNING, RETRY_WAIT, SUCCEEDED, PARTIAL_FAILED, FAILED }

    public record Item(UUID id, UUID taskId, int ordinal, String inputRef, ItemState itemState,
            int attemptCount, String resultRef, String failureCode) { }

    public enum ItemState { QUEUED, RUNNING, RETRY_WAIT, SUCCEEDED, FAILED }

    public ModelTask {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public boolean terminal() {
        return state == State.SUCCEEDED || state == State.PARTIAL_FAILED || state == State.FAILED;
    }
}
