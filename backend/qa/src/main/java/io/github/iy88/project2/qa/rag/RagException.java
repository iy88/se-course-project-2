package io.github.iy88.project2.qa.rag;

/** RAG failure carrying a stable public failure code; dependencies never masquerade as empty. */
public final class RagException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;
    public static final String CONTEXT_LIMIT_EXCEEDED = "QA_CONTEXT_LIMIT_EXCEEDED";
    public static final String CONTEXT_COUNT_UNAVAILABLE = "QA_CONTEXT_COUNT_UNAVAILABLE";
    public static final String SEARCH_UNAVAILABLE = "RAG_SEARCH_UNAVAILABLE";
    public static final String MEDIA_UNAVAILABLE = "RAG_MEDIA_UNAVAILABLE";
    public static final String RERANK_UNAVAILABLE = "RAG_RERANK_UNAVAILABLE";
    public static final String RERANK_INVALID = "RAG_RERANK_INVALID";
    public static final String QUERY_EMBEDDING_UNAVAILABLE = "RAG_QUERY_EMBEDDING_UNAVAILABLE";
    public static final String QUERY_VECTOR_INVALID = "RAG_QUERY_VECTOR_INVALID";
    public static final String INVALID_PATH = "RAG_INVALID_PATH";
    public static final String INVALID_REQUEST = "RAG_INVALID_REQUEST";
    private final String code;

    public RagException(String code, String message) {
        super(message);
        this.code = code;
    }

    public RagException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
