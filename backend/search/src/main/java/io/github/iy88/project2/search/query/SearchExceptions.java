package io.github.iy88.project2.search.query;

import java.time.Instant;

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

    public static final class RankingBuildTimeout extends SearchUnavailable {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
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

    public static class ModelBudgetExceeded extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final Instant retryAt;
        private final Long retryAfterSeconds;

        public ModelBudgetExceeded(Instant retryAt, Long retryAfterSeconds) {
            super("The current account model budget is exhausted");
            this.retryAt = retryAt;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public Instant retryAt() {
            return retryAt;
        }

        public Long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public static class ModelBudgetConcurrencyLimited extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        public ModelBudgetConcurrencyLimited() {
            super("The current account model budget has no free in-flight capacity");
        }
    }
}
