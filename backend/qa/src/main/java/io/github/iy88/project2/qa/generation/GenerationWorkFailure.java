package io.github.iy88.project2.qa.generation;

/** Typed failure from the RAG/model callback with an explicit safe-retry classification. */
public class GenerationWorkFailure extends RuntimeException {
    private final String failureCode;
    private final boolean retryable;

    public GenerationWorkFailure(String failureCode, boolean retryable, Throwable cause) {
        super(failureCode, cause);
        if (failureCode == null || failureCode.isBlank()) {
            throw new IllegalArgumentException("failureCode must not be blank");
        }
        this.failureCode = failureCode;
        this.retryable = retryable;
    }

    public GenerationWorkFailure(String failureCode, boolean retryable) {
        this(failureCode, retryable, null);
    }

    public String failureCode() {
        return failureCode;
    }

    public boolean retryable() {
        return retryable;
    }
}
