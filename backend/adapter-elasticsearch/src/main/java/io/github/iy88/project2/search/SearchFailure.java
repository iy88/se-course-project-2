package io.github.iy88.project2.search;

public final class SearchFailure extends RuntimeException {
    public enum Kind {
        UNAVAILABLE, AUTHENTICATION, AUTHORIZATION, REQUEST, RESPONSE, BULK_ITEM
    }

    private final Kind kind;

    public SearchFailure(Kind kind, String diagnostic) {
        super("Elasticsearch " + kind + " (" + diagnostic + ")");
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
