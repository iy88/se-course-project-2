package io.github.iy88.project2.search.query;

public final class SearchExceptions {
    private SearchExceptions() {
    }

    public static class SearchUnavailable extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public SearchUnavailable(Throwable cause) {
            super("Required course search dependency is unavailable", cause);
        }

        public SearchUnavailable() {
            super("Required course search dependency is unavailable");
        }
    }

    /** The requested snapshot is gone or its page no longer matches the current catalog. */
    public static class SearchSnapshotExpired extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public SearchSnapshotExpired() {
            super("The course search snapshot is no longer available");
        }
    }

    public static class DiscoveryUnavailable extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public DiscoveryUnavailable() {
            super("Course discovery is temporarily unavailable");
        }

        public DiscoveryUnavailable(Throwable cause) {
            super("Course discovery is temporarily unavailable", cause);
        }
    }

    public static class InvalidSearchRequest extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public InvalidSearchRequest(String message) {
            super(message);
        }
    }
}
