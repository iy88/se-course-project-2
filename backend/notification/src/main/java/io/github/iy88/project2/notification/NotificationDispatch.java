package io.github.iy88.project2.notification;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;

import java.util.UUID;

/** Builds the common notification task envelope so initial and retry dispatches stay identical. */
final class NotificationDispatch {
    private NotificationDispatch() {
    }

    static MessageEnvelope envelope(UUID recoveryEpoch, UUID intentId, int dispatchNo) {
        return new MessageEnvelope(UUID.randomUUID(), recoveryEpoch, MessageKind.TASK,
                NotificationRoutes.SCHEMA_VERSION, NotificationRoutes.PRODUCER, NotificationRoutes.SOURCE_TYPE,
                intentId, 1, intentId, NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY,
                dispatchNo, intentId.toString(), null, null);
    }

    static String dedupeDigest(UUID intentId, int dispatchNo) {
        return NotificationDigests.sha256(NotificationRoutes.INBOX_ROUTING_KEY, intentId.toString(),
                Integer.toString(dispatchNo));
    }
}
