package io.github.iy88.project2.qa.stream;

/** Failure codes shared by stream persistence, batch credentials, and SSE subscriptions. */
public final class StreamException extends RuntimeException {
    public enum Code {
        INVALID_REQUEST,
        STALE_GENERATION,
        BATCH_CONFLICT,
        BATCH_GAP,
        TERMINAL_CONFLICT,
        CONNECTION_LIMITED,
        LEASE_UNAVAILABLE,
        ACCESS_DENIED
    }

    private final Code code;

    public StreamException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public StreamException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
