package io.github.iy88.project2.http;

import java.util.Map;
import org.springframework.http.HttpStatus;

public final class ApiFailure extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private final Map<String, ?> details;

    public ApiFailure(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public ApiFailure(HttpStatus status, String code, String message, Map<String, ?> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? null : Map.copyOf(details);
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
}
