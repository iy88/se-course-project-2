package io.github.iy88.project2.http;

final class AccountRateLimited extends RuntimeException {
    private final long retryAfter;

    AccountRateLimited(long retryAfter) {
        this.retryAfter = retryAfter;
    }

    long retryAfter() {
        return retryAfter;
    }
}
