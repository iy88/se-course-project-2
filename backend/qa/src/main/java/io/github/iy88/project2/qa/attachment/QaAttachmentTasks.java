package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Durable cleanup intents for temporary QA attachment objects and derived extraction data. */
@Component
public class QaAttachmentTasks {
    public static final String EXCHANGE = "project2.task";
    public static final String CLEANUP_ROUTING_KEY = "qa.attachment.cleanup";
    public static final String CLEANUP_QUEUE = "project2.task.qa.attachment.cleanup";
    public static final String PRODUCER = "qa";
    public static final String CLEANUP_TYPE = "qa_attachment_cleanup";
    public static final OutboxRoute CLEANUP_ROUTE = new OutboxRoute(EXCHANGE, CLEANUP_ROUTING_KEY);

    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    public QaAttachmentTasks(RuntimeStateStore runtime, OutboxStore store) {
        this.runtime = runtime;
        this.store = store;
    }

    public void cleanupAttachment(UUID attachmentId, Instant when) {
        persist("attachment", attachmentId, when);
    }

    public void cleanupUpload(UUID uploadId, Instant when) {
        persist("upload", uploadId, when);
    }

    public void cleanupObject(UUID objectId, Instant when) {
        persist("object", objectId, when);
    }

    private void persist(String kind, UUID id, Instant when) {
        UUID epoch = runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(QaAttachmentFailure::unavailable);
        String payloadRef = kind + ":" + id;
        UUID taskId = UUID.randomUUID();
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", PRODUCER,
                CLEANUP_TYPE, id, 1, taskId, EXCHANGE, CLEANUP_ROUTING_KEY, 1, payloadRef, null, null);
        store.persist(new MessageIntent(envelope, digest(payloadRef + ":" + taskId), when));
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
