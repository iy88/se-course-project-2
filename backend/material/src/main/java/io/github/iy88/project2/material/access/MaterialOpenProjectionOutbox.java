package io.github.iy88.project2.material.access;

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
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Records the statistics.material-open task in the same transaction as a new material open fact.
 * The task carries only the fact identifier; statistics projects committed facts from its durable
 * checkpoint cursor.
 */
@Component
public class MaterialOpenProjectionOutbox {
    public static final String EXCHANGE = "project2.task";
    public static final String ROUTING_KEY = "statistics.material-open";
    public static final String QUEUE = EXCHANGE + "." + ROUTING_KEY;
    public static final String SCHEMA_VERSION = "1";
    public static final String PRODUCER = "material";
    public static final String SOURCE_TYPE = "statistics_material_open";
    public static final String CONSUMER_NAME = ROUTING_KEY;
    public static final String SCOPE_KEY = "global";
    public static final OutboxRoute ROUTE = new OutboxRoute(EXCHANGE, ROUTING_KEY);
    private static final int INITIAL_DISPATCH = 1;

    private final RuntimeStateStore runtime;
    private final OutboxStore outbox;

    public MaterialOpenProjectionOutbox(RuntimeStateStore runtime, OutboxStore outbox) {
        this.runtime = runtime;
        this.outbox = outbox;
    }

    public void record(UUID eventId, Instant occurredAt) {
        if (eventId == null || occurredAt == null) {
            throw new IllegalArgumentException("Material open projection task is invalid.");
        }
        UUID recoveryEpoch = runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(() -> MaterialFailure.unavailable(
                        "Material open projection is temporarily unavailable."));
        String payloadRef = eventId.toString();
        var envelope = new MessageEnvelope(UUID.randomUUID(), recoveryEpoch, MessageKind.TASK,
                SCHEMA_VERSION, PRODUCER, SOURCE_TYPE, eventId, 1, eventId, EXCHANGE, ROUTING_KEY,
                INITIAL_DISPATCH, payloadRef, null, null);
        outbox.persist(new MessageIntent(envelope, digest(payloadRef), occurredAt));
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
