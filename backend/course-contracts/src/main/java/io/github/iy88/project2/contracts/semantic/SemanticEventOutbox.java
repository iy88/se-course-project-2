package io.github.iy88.project2.contracts.semantic;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/** Registers semantic invalidations in the transaction that owns each fact. */
public final class SemanticEventOutbox {
    private final OutboxStore store;
    private final RuntimeStateStore runtime;
    private final boolean enabled;

    public SemanticEventOutbox(OutboxStore store, RuntimeStateStore runtime) {
        this(store, runtime, true);
    }

    public SemanticEventOutbox(OutboxStore store, RuntimeStateStore runtime, boolean enabled) {
        this.store = store;
        this.runtime = runtime;
        this.enabled = enabled;
    }

    public void courseChanged(UUID courseId, String sourceVersion, Instant now) {
        record(SemanticTopology.COURSE_CHANGED, courseId.toString(), sourceVersion, now);
    }

    public void learningConfirmed(UUID accountId, String sourceVersion, Instant now) {
        record(SemanticTopology.LEARNING_CONFIRMED, accountId.toString(), sourceVersion, now);
    }

    public void generationChanged(String generation, String sourceVersion, Instant now) {
        record(SemanticTopology.GENERATION_CHANGED, generation, sourceVersion, now);
    }

    public void accountInvalidated(UUID accountId, String sourceVersion, Instant now) {
        record(SemanticTopology.ACCOUNT_INVALIDATED, accountId.toString(), sourceVersion, now);
    }

    private void record(String route, String scope, String sourceVersion, Instant now) {
        if (!enabled) {
            return;
        }
        AsyncRuntimeState state = runtime.current()
                .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
        // Recovery rebuilds projections from authoritative facts committed while fenced.
        if (state.gateState() != AsyncRuntimeState.GateState.OPEN) {
            return;
        }
        String payload = scope + "\n" + sourceVersion;
        UUID id = UUID.nameUUIDFromBytes((route + "\n" + payload)
                .getBytes(StandardCharsets.UTF_8));
        UUID sourceId = SemanticTopology.GENERATION_CHANGED.equals(route)
                ? UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)) : UUID.fromString(scope);
        var envelope = new MessageEnvelope(UUID.randomUUID(), state.recoveryEpoch(), MessageKind.EVENT,
                "1", "semantic-source", route, sourceId, 1, id, SemanticTopology.EVENT_EXCHANGE, route,
                1, payload, null, null);
        store.persist(new MessageIntent(envelope, id.toString(), now));
    }
}
