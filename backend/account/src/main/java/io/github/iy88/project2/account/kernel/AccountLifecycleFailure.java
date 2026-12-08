package io.github.iy88.project2.account.kernel;

import java.util.Map;

public final class AccountLifecycleFailure extends RuntimeException {
    private final int statusCode;
    private final String code;
    private final Map<String, ?> details;

    public AccountLifecycleFailure(int statusCode, String code, String message, Map<String, ?> details) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
        this.details = Map.copyOf(details);
    }

    public AccountLifecycleFailure(int statusCode, String code, String message) {
        this(statusCode, code, message, Map.of());
    }

    public int statusCode() {
        return statusCode;
    }

    public String code() {
        return code;
    }

    public Map<String, ?> details() {
        return details;
    }

    public static AccountLifecycleFailure input(String field) {
        return new AccountLifecycleFailure(422, "INPUT_INVALID", "Check the supplied fields.",
                Map.of("fields", java.util.List.of(field)));
    }

    public static AccountLifecycleFailure unavailable() {
        return new AccountLifecycleFailure(503, "DEPENDENCY_UNAVAILABLE", "Please try again later.");
    }
}
