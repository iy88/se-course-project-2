package io.github.iy88.project2.notification;

/** Published subject and event identifiers accepted by the notification contract. */
public final class NotificationEvents {
    public static final String COURSE_MAINTENANCE_ITEM = "COURSE_MAINTENANCE_ITEM";
    public static final String COURSE_REVIEW_REQUEST = "COURSE_REVIEW_REQUEST";
    public static final String FEEDBACK = "FEEDBACK";

    public static final String COURSE_REVIEW_SUBMITTED = "COURSE_REVIEW_SUBMITTED";
    public static final String COURSE_POOL_AVAILABLE = "COURSE_POOL_AVAILABLE";
    public static final String COURSE_ADMIN_FALLBACK = "COURSE_ADMIN_FALLBACK";
    public static final String COURSE_TRANSFER_REQUESTED = "COURSE_TRANSFER_REQUESTED";
    public static final String COURSE_ASSIGNED = "COURSE_ASSIGNED";
    public static final String COURSE_CLAIMED = "COURSE_CLAIMED";
    public static final String COURSE_TRANSFER_RESOLVED = "COURSE_TRANSFER_RESOLVED";
    public static final String COURSE_PROGRESS_UPDATED = "COURSE_PROGRESS_UPDATED";
    public static final String COURSE_COMPLETED = "COURSE_COMPLETED";

    public static final String FEEDBACK_ADMIN_FALLBACK = "FEEDBACK_ADMIN_FALLBACK";
    public static final String FEEDBACK_DISPUTED = "FEEDBACK_DISPUTED";
    public static final String FEEDBACK_TRANSFER_REQUESTED = "FEEDBACK_TRANSFER_REQUESTED";
    public static final String FEEDBACK_ASSIGNED = "FEEDBACK_ASSIGNED";
    public static final String FEEDBACK_REPLIED = "FEEDBACK_REPLIED";

    private NotificationEvents() {
    }
}
