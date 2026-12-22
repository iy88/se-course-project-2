package io.github.iy88.project2.search.embedding;

import java.time.Instant;

public final class EmbeddingUnavailable extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final String code;
    private final Instant retryAt;

    public EmbeddingUnavailable(String code, Throwable cause) {
        this(code, cause, null);
    }

    public EmbeddingUnavailable(String code, Throwable cause, Instant retryAt) {
        super(code, cause);
        this.code = code;
        this.retryAt = retryAt;
    }

    public String code() {
        return code;
    }

    public Instant retryAt() {
        return retryAt;
    }
}
