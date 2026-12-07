package io.github.iy88.project2.http;

import java.util.Map;
import org.springframework.http.HttpStatus;

final class AccountSecurityFailures {
    static final String BAD_CODE = "EMAIL_VERIFICATION_INVALID";
    static final String IN_USE = "EMAIL_IN_USE";
    static final String UNCHANGED = "EMAIL_UNCHANGED";

    private AccountSecurityFailures() { }

    static ApiFailure unavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Account service is temporarily unavailable.");
    }

    static ApiFailure authenticate() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
    }

    static ApiFailure csrf() {
        return new ApiFailure(HttpStatus.FORBIDDEN, "CSRF_INVALID", "Request could not be verified.");
    }

    static ApiFailure input(String field) {
        return new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, "INPUT_INVALID", "Invalid input.",
                Map.of("fields", Map.of(field, "The supplied value is invalid.")));
    }

    static ApiFailure result(String code) {
        return switch (code) {
            case BAD_CODE -> new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, code,
                    "The verification code could not be used.");
            case IN_USE -> new ApiFailure(HttpStatus.CONFLICT, code, "This email is not available.");
            case UNCHANGED -> new ApiFailure(HttpStatus.CONFLICT, code, "Enter a different email address.");
            default -> new ApiFailure(HttpStatus.CONFLICT, code, "The request conflicts with a previous operation.");
        };
    }
}
