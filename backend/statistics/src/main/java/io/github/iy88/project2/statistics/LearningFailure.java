package io.github.iy88.project2.statistics;

/** Failure raised by the learning aggregate; mapped to the shared API error envelope at the edge. */
public class LearningFailure extends RuntimeException {
    private final int status;
    private final String code;

    public LearningFailure(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
