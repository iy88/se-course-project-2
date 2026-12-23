package io.github.iy88.project2.semantic.async;

import java.util.UUID;

public interface SemanticDirty {
    enum NetworkState {
        IDLE, UPDATING, FAILED
    }

    default NetworkState networkState(String generation) {
        return NetworkState.IDLE;
    }

    default void mark(SemanticTaskType type, String scopeKey) {
        mark(type, scopeKey, null, null);
    }

    /** Merges newly committed facts into the pending window in the caller's transaction. */
    void mark(SemanticTaskType type, String scopeKey, String generation, Long corpusRevision);

    default void bootstrap() {
        mark(SemanticTaskType.VECTOR, "*");
    }

    /** Arm a one-shot wake-up without dispatching work for unpublished content. */
    void awaitFirstPublication(UUID courseId);

    /** Registers a complete learner rebuild even if the active corpus revision did not change. */
    default void markRecovery(String generation, long corpusRevision) {
        mark(SemanticTaskType.CORPUS, generation, generation, corpusRevision);
    }

    boolean updating(SemanticTaskType type, String scopeKey);

    /** Claims a global scan receipt and marks the account in the same transaction as its checkpoint. */
    boolean dispatchLearner(String generation, long corpusRevision, UUID accountId, UUID batchId);
}
