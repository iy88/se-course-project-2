package io.github.iy88.project2.semantic.async;

import java.util.UUID;

@FunctionalInterface
public interface SemanticPageCalculator {
    /** Reads and computes one bounded unit outside the task's write transaction. */
    PreparedPage prepare(SemanticTaskType type, String scopeKey, String generation, Long corpusRevision,
            UUID batchId, String checkpoint, int pageAttempt);
}
