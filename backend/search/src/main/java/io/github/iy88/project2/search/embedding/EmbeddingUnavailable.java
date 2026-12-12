package io.github.iy88.project2.search.embedding;

public final class EmbeddingUnavailable extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final String code;

    public EmbeddingUnavailable(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
