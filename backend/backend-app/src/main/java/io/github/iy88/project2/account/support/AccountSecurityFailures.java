package io.github.iy88.project2.account.support;

import io.github.iy88.project2.http.ApiFailure;

import java.util.Map;
import org.springframework.http.HttpStatus;

public final class AccountSecurityFailures {
    public static final String BAD_CODE = "EMAIL_VERIFICATION_INVALID";
    public static final String IN_USE = "EMAIL_IN_USE";
    public static final String NOT_REGISTERED = "EMAIL_NOT_REGISTERED";
    public static final String INVITATION_CONFLICT = "INVITATION_CONFLICT";
    public static final String UNCHANGED = "EMAIL_UNCHANGED";

    private AccountSecurityFailures() { }

    public static ApiFailure unavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Account service is temporarily unavailable.");
    }

    public static ApiFailure authenticate() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
    }

    public static ApiFailure csrf() {
        return new ApiFailure(HttpStatus.FORBIDDEN, "CSRF_INVALID", "Request could not be verified.");
    }

    public static ApiFailure input(String field) {
        return new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, "INPUT_INVALID", "Invalid input.",
                Map.of("fields", Map.of(field, "The supplied value is invalid.")));
    }

    public static ApiFailure result(String code) {
        return switch (code) {
            case BAD_CODE -> new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, code,
                    "The verification code could not be used.");
            case IN_USE -> new ApiFailure(HttpStatus.CONFLICT, code, "This email is already registered.");
            case NOT_REGISTERED -> new ApiFailure(HttpStatus.NOT_FOUND, code, "This email is not registered.");
            case INVITATION_CONFLICT -> new ApiFailure(HttpStatus.CONFLICT, code,
                    "This email has a pending invitation.");
            case UNCHANGED -> new ApiFailure(HttpStatus.CONFLICT, code, "Enter a different email address.");
            default -> new ApiFailure(HttpStatus.CONFLICT, code, "The request conflicts with a previous operation.");
        };
    }
}
