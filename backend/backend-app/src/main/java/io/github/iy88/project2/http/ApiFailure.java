package io.github.iy88.project2.http;

import java.util.Map;
import org.springframework.http.HttpStatus;

public final class ApiFailure extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private final Map<String, ?> details;
    private final Long retryAfterSeconds;

    public ApiFailure(HttpStatus status, String code, String message) {
        this(status, code, message, null, null);
    }

    public ApiFailure(HttpStatus status, String code, String message, Map<String, ?> details) {
        this(status, code, message, details, null);
    }

    public ApiFailure(HttpStatus status, String code, String message, Map<String, ?> details,
            Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? null : Map.copyOf(details);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public HttpStatus status() {
        return status;
    }

    public Map<String, ?> details() {
        return details;
    }

    public String code() {
        return code;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
