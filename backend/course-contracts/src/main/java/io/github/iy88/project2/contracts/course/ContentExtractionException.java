package io.github.iy88.project2.contracts.course;

/** Extraction failure with an explicit permanent or retryable disposition. */
public final class ContentExtractionException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final boolean retryable;

    public ContentExtractionException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    public ContentExtractionException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
