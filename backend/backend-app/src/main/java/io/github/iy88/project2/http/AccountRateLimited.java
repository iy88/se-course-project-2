package io.github.iy88.project2.http;

final class AccountRateLimited extends RuntimeException {
    private final long retryAfter;
    private final String code;

    AccountRateLimited(long retryAfter) {
        this(retryAfter, "ACCOUNT_ENTRY_RATE_LIMITED");
    }

    AccountRateLimited(long retryAfter, String code) {
        this.retryAfter = retryAfter;
        this.code = code;
    }

    String code() {
        return code;
    }

    long retryAfter() {
        return retryAfter;
    }
}
