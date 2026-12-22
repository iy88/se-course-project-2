package io.github.iy88.project2.qa.generation;

/** Typed failure from the RAG/model callback with an explicit safe-retry classification. */
public class GenerationWorkFailure extends RuntimeException {
    private final String failureCode;
    private final boolean retryable;
    private final java.time.Instant retryAfter;

    public GenerationWorkFailure(String failureCode, boolean retryable, Throwable cause) {
        this(failureCode, retryable, cause, null);
    }

    public GenerationWorkFailure(String failureCode, boolean retryable) {
        this(failureCode, retryable, null, null);
    }

    public GenerationWorkFailure(String failureCode, boolean retryable, Throwable cause,
            java.time.Instant retryAfter) {
        super(failureCode, cause);
        if (failureCode == null || failureCode.isBlank()) {
            throw new IllegalArgumentException("failureCode must not be blank");
        }
        this.failureCode = failureCode;
        this.retryable = retryable;
        this.retryAfter = retryable ? retryAfter : null;
    }

    public GenerationWorkFailure(String failureCode, boolean retryable, java.time.Instant retryAfter) {
        this(failureCode, retryable, null, retryAfter);
    }

    public String failureCode() {
        return failureCode;
    }

    public boolean retryable() {
        return retryable;
    }

    /** Earliest provider-directed retry time, or null when only local backoff applies. */
    public java.time.Instant retryAfter() {
        return retryAfter;
    }
}
