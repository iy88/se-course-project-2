package io.github.iy88.project2.material.tasks;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.kernel.MaterialFailure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Outbox tasks owned by the material slice. Tasks only carry identifiers, never file content. */
@Component
public class MaterialTasks {
    public static final String EXCHANGE = "project2.task";
    public static final String EXTRACT_ROUTING_KEY = "material.extract";
    public static final String EXTRACT_QUEUE = "project2.task.material.extract";
    public static final String CLEANUP_ROUTING_KEY = "material.cleanup";
    public static final String CLEANUP_QUEUE = "project2.task.material.cleanup";
    public static final String PRODUCER = "material";
    public static final String EXTRACTION_TYPE = "material_extraction";
    public static final String CLEANUP_TYPE = "material_cleanup";
    public static final OutboxRoute EXTRACT_ROUTE = new OutboxRoute(EXCHANGE, EXTRACT_ROUTING_KEY);
    public static final OutboxRoute CLEANUP_ROUTE = new OutboxRoute(EXCHANGE, CLEANUP_ROUTING_KEY);

    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    public MaterialTasks(RuntimeStateStore runtime, OutboxStore store) {
        this.runtime = runtime;
        this.store = store;
    }

    public Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    public void extraction(UUID versionId, int attempt, int dispatchNo, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Material extraction is temporarily unavailable."));
        String payloadRef = versionId + ":" + attempt;
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", PRODUCER,
                EXTRACTION_TYPE, versionId, 1, versionId, EXCHANGE, EXTRACT_ROUTING_KEY, dispatchNo, payloadRef,
                null, null);
        store.persist(new MessageIntent(envelope, digest(payloadRef + ":" + dispatchNo), when));
    }

    public void cleanup(UUID objectId, String objectKey, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Object cleanup is temporarily unavailable."));
        String payloadRef = objectId + ":" + objectKey;
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", PRODUCER,
                CLEANUP_TYPE, objectId, 1, objectId, EXCHANGE, CLEANUP_ROUTING_KEY, 1, payloadRef, null, null);
        store.persist(new MessageIntent(envelope, digest(payloadRef), when));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
