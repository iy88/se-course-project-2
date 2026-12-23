package io.github.iy88.project2.qa.attachment;

/** Extraction failure split into retryable dependency faults and permanent content failures. */
public final class QaAttachmentExtractionFailure extends RuntimeException {
    private final String failureCode;
    private final boolean retryable;

    public QaAttachmentExtractionFailure(String failureCode, String message, boolean retryable) {
        super(message);
        this.failureCode = failureCode;
        this.retryable = retryable;
    }

    public String failureCode() {
        return failureCode;
    }

    public boolean retryable() {
        return retryable;
    }
}
