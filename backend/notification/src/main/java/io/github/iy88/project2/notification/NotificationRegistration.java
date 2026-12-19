package io.github.iy88.project2.notification;

/**
 * Business modules register durable notification intents inside their own transaction after the
 * source state and history have been written. The call participates in the caller's transaction.
 */
public interface NotificationRegistration {

    void register(NotificationIntent intent);
}
