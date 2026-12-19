package io.github.iy88.project2.notification;

/** Domain failure mapped onto the shared HTTP error envelope by the application adapter. */
public final class NotificationFailure extends RuntimeException {
    private final int status;
    private final String code;

    public NotificationFailure(int status, String code, String message) {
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

    public static NotificationFailure notFound() {
        return new NotificationFailure(404, "NOTIFICATION_NOT_FOUND", "通知不存在或不可见。");
    }

    public static NotificationFailure unavailable() {
        return new NotificationFailure(503, "NOTIFICATION_UNAVAILABLE", "暂时无法读取通知，请稍后重试。");
    }
}
