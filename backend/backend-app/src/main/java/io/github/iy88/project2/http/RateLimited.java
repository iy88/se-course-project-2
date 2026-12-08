package io.github.iy88.project2.http;

public final class RateLimited extends RuntimeException {
    private final long retryAfter;
    private final String code;

    public RateLimited(long retryAfter) {
        this(retryAfter, "ACCOUNT_ENTRY_RATE_LIMITED");
    }

    public RateLimited(long retryAfter, String code) {
        this.retryAfter = retryAfter;
        this.code = code;
    }

    public String code() {
        return code;
    }

    public long retryAfter() {
        return retryAfter;
    }
}
