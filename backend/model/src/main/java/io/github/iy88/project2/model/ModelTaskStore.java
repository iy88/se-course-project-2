package io.github.iy88.project2.model;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Persistence boundary for durable model tasks and execution generations. */
public interface ModelTaskStore {
    boolean insert(ModelTask task);

    Optional<ModelTask> find(UUID taskId);

    Optional<ModelTask> findByCallerRequest(String caller, UUID requestId);

    /** Locks the task, advances dispatch_no/execution_epoch and returns the claimed task if eligible. */
    Optional<ModelTask> claim(UUID taskId, Instant now, Instant executionDeadline);

    boolean verifyExecution(UUID taskId, long executionEpoch, Instant now);

    /** Conditionally completes a task; an identical terminal replay returns true without overwriting. */
    boolean complete(UUID taskId, long executionEpoch, ModelTask.State state, String resultRef, Instant endedAt);

    boolean markRetryWait(UUID taskId, long executionEpoch, Instant nextAttemptAt);
}
