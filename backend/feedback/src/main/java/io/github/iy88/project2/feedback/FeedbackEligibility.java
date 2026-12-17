package io.github.iy88.project2.feedback;

/**
 * Account capability port used when feedback must re-check whether a handler may still act. The
 * adapter lives in backend-app and reads the shared identity contract, never account tables.
 */
public interface FeedbackEligibility {

    boolean eligibleHandler(java.util.UUID accountId);

    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super(cause);
        }
    }
}
