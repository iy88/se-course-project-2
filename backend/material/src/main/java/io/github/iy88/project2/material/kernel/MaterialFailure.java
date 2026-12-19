package io.github.iy88.project2.material.kernel;

public final class MaterialFailure extends RuntimeException {
    private final int statusCode;
    private final String code;

    public MaterialFailure(int statusCode, String code, String message) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int statusCode() {
        return statusCode;
    }

    public String code() {
        return code;
    }

    public static MaterialFailure notFound(String code, String message) {
        return new MaterialFailure(404, code, message);
    }

    public static MaterialFailure conflict(String code, String message) {
        return new MaterialFailure(409, code, message);
    }

    public static MaterialFailure forbidden(String code, String message) {
        return new MaterialFailure(403, code, message);
    }

    public static MaterialFailure unprocessable(String code, String message) {
        return new MaterialFailure(422, code, message);
    }

    public static MaterialFailure unavailable(String message) {
        return new MaterialFailure(503, "DEPENDENCY_UNAVAILABLE", message);
    }
}
