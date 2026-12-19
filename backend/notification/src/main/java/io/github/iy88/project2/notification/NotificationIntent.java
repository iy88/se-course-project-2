package io.github.iy88.project2.notification;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable source event and recipient snapshot supplied by course or feedback. Free-form summaries
 * and business links are intentionally absent: presentation templates belong to this module.
 */
public record NotificationIntent(
        String subjectType,
        UUID subjectId,
        String eventKey,
        String eventType,
        Instant occurredAt,
        Set<UUID> recipientIds,
        UUID transferId) {

    public NotificationIntent {
        recipientIds = recipientIds == null ? null
                : Collections.unmodifiableSet(new LinkedHashSet<>(recipientIds));
    }
}
