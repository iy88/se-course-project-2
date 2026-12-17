package io.github.iy88.project2.feedback;

import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationIntent;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Business-side notification registration for feedback transitions, using the caller transaction. */
final class FeedbackNotifications {
    private final NotificationRegistration registration;
    private final ActiveAdministratorReader administrators;

    FeedbackNotifications(NotificationRegistration registration, ActiveAdministratorReader administrators) {
        this.registration = registration;
        this.administrators = administrators;
    }

    void toAdministrators(UUID feedbackId, String eventKey, String eventType, Instant occurredAt) {
        if (registration == null) {
            return;
        }
        register(feedbackId, eventKey, eventType, occurredAt, activeAdministratorIds());
    }

    Set<UUID> activeAdministratorIds() {
        if (administrators == null) {
            throw FeedbackFailure.unavailable();
        }
        Set<UUID> recipientIds;
        try {
            recipientIds = administrators.listActiveAdministratorIds();
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
        if (recipientIds == null) {
            throw FeedbackFailure.unavailable();
        }
        return new TreeSet<>(recipientIds);
    }

    void toAccount(UUID feedbackId, String eventKey, String eventType, Instant occurredAt, UUID recipientId) {
        if (registration == null || recipientId == null) {
            return;
        }
        register(feedbackId, eventKey, eventType, occurredAt, Set.of(recipientId));
    }

    private void register(UUID feedbackId, String eventKey, String eventType, Instant occurredAt,
            Set<UUID> recipientIds) {
        if (recipientIds == null || recipientIds.isEmpty()) {
            return;
        }
        registration.register(new NotificationIntent(NotificationEvents.FEEDBACK, feedbackId, eventKey,
                eventType, occurredAt, recipientIds, null));
    }
}
