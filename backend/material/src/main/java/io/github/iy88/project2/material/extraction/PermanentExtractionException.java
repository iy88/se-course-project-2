package io.github.iy88.project2.material.extraction;

/**
 * Reports a permanent extraction failure. The same file cannot be extracted on a retry, so the
 * owning extraction attempt is failed instead of being scheduled again.
 */
public class PermanentExtractionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public PermanentExtractionException(String message) {
        super(message);
    }
}
