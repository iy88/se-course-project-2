package io.github.iy88.project2.notification;

/** Fixed common envelope route and queue identifiers for notification inbox delivery. */
public final class NotificationRoutes {
    public static final String EXCHANGE = "project2.task";
    public static final String INBOX_ROUTING_KEY = "notification.inbox";
    public static final String INBOX_QUEUE = "project2.task.notification.inbox";
    public static final String PRODUCER = "notification";
    public static final String SOURCE_TYPE = "notification_intent";
    public static final String SCHEMA_VERSION = "1";
    public static final String CONSUMER_NAME = "notification.inbox";
    public static final String SCOPE_KEY = "root";

    private NotificationRoutes() {
    }
}
