package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.UUID;

/** Shared provider admission for query and index embeddings. No caller transaction may be held. */
public interface EmbeddingAdmissionPort {
    record Allocated(UUID permitId, Instant grantedAt, Instant sendBefore, Instant expiresAt)
            implements Admission { }

    record Denied(Reason reason, Instant retryNotBefore) implements Admission { }

    sealed interface Admission permits Allocated, Denied { }

    enum Reason { REQUEST_BUDGET, INPUT_BUDGET, IN_FLIGHT, UNAVAILABLE }

    /** inputUnits counts UTF-8 input bytes, not provider-reported tokens. */
    Admission acquire(UUID attemptId, long inputUnits);

    /** Rechecks the original permit at dispatch without acquiring or debiting again. */
    boolean verify(Allocated permit);

    /** Idempotently releases the in-flight slot. It does not refund window budgets. */
    void release(UUID permitId);
}
