package io.github.iy88.project2.course;

import java.util.Map;

/** Domain failure carrying the HTTP status and OpenAPI error code expected by the course endpoints. */
public final class CourseFailure extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> details;

    private CourseFailure(int status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? null : Map.copyOf(details);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }

    public static CourseFailure badRequest(String code, String message) {
        return new CourseFailure(400, code, message, null);
    }

    public static CourseFailure invalidInput(String code, String message) {
        return new CourseFailure(422, code, message, null);
    }

    public static CourseFailure forbidden() {
        return new CourseFailure(403, "FORBIDDEN", "Permission denied.", null);
    }

    public static CourseFailure forbidden(String code, String message) {
        return new CourseFailure(403, code, message, null);
    }

    public static CourseFailure notFound(String code, String message) {
        return new CourseFailure(404, code, message, null);
    }

    public static CourseFailure conflict(String code, String message) {
        return new CourseFailure(409, code, message, null);
    }

    public static CourseFailure conflict(String code, String message, Map<String, Object> details) {
        return new CourseFailure(409, code, message, details);
    }

    public static CourseFailure unavailable() {
        return new CourseFailure(503, "DEPENDENCY_UNAVAILABLE", "A required dependency is unavailable.", null);
    }
}
