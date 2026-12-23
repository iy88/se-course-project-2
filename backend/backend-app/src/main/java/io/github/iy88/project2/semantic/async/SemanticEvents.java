package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

final class SemanticEvents {
    private static final String CONSUMER = "semantic.invalidate";
    private final RuntimeStateStore runtime;
    private final ConsumerReceiptStore receipts;
    private final TransactionRunner transactions;
    private final SemanticDirty dirty;
    private final Clock clock;
    private boolean startupRefreshPending = true;

    SemanticEvents(RuntimeStateStore runtime, ConsumerReceiptStore receipts, TransactionRunner transactions,
            SemanticDirty dirty, Clock clock) {
        this.runtime = runtime;
        this.receipts = receipts;
        this.transactions = transactions;
        this.dirty = dirty;
        this.clock = clock;
    }

    DeliveryDisposition consume(MessageEnvelope envelope) {
        String route = envelope.routingKey();
        if (!validEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        String[] reference = envelope.payloadRef().split("\n", 2);
        if (!validReference(envelope, reference)) {
            return DeliveryDisposition.STALE;
        }
        if (SemanticTopology.GENERATION_CHANGED.equals(route)) {
            return consumeOnce(envelope, "*", SemanticTaskType.VECTOR);
        }
        String scope = reference[0];
        SemanticTaskType type = SemanticTopology.COURSE_CHANGED.equals(route)
                ? SemanticTaskType.VECTOR : SemanticTaskType.PERSONAL;
        return consumeOnce(envelope, scope, type);
    }

    private static boolean validEnvelope(MessageEnvelope envelope) {
        String route = envelope.routingKey();
        return envelope.kind() == MessageKind.EVENT && SemanticTopology.EVENT_EXCHANGE.equals(envelope.destination())
                && "semantic-source".equals(envelope.producer()) && "1".equals(envelope.schemaVersion())
                && route.equals(envelope.sourceType()) && envelope.dispatchNo() == 1
                && envelope.sourceVersion() == 1 && SemanticTopology.EVENTS.contains(route);
    }

    private static boolean validReference(MessageEnvelope envelope, String[] reference) {
        if (reference.length != 2 || reference[0].isBlank() || reference[1].isBlank()) {
            return false;
        }
        String route = envelope.routingKey();
        UUID expected = UUID.nameUUIDFromBytes((route + "\n" + envelope.payloadRef()).getBytes(StandardCharsets.UTF_8));
        return expected.equals(envelope.eventOrTaskId()) && (SemanticTopology.GENERATION_CHANGED.equals(route)
                ? UUID.nameUUIDFromBytes(reference[0].getBytes(StandardCharsets.UTF_8)).equals(envelope.sourceId())
                : envelope.sourceId().toString().equals(reference[0]));
    }

    private DeliveryDisposition consumeOnce(MessageEnvelope envelope, String scope, SemanticTaskType type) {
        return transactions.inTransaction(() -> {
            AsyncRuntimeState current = runtime.lockCurrent()
                    .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
            if (!current.recoveryEpoch().equals(envelope.recoveryEpoch())) {
                return DeliveryDisposition.STALE;
            }
            if (current.gateState() != AsyncRuntimeState.GateState.OPEN) {
                return DeliveryDisposition.DEFERRED;
            }
            var key = new ConsumerReceiptKey(envelope.eventOrTaskId(), CONSUMER, scope);
            if (!receipts.claim(key, clock.instant())) {
                return DeliveryDisposition.DUPLICATE;
            }
            dirty.mark(type, scope);
            receipts.complete(key);
            return DeliveryDisposition.PROCESSED;
        });
    }

    synchronized void bootstrap() {
        bootstrap(null);
    }

    synchronized void recover(UUID recoveryEpoch) {
        bootstrap(recoveryEpoch);
    }

    private void bootstrap(UUID recoveryEpoch) {
        boolean open = transactions.inTransaction(() -> runtime.lockCurrent()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .filter(state -> recoveryEpoch == null || state.recoveryEpoch().equals(recoveryEpoch))
                .map(this::bootstrapOpenEpoch)
                .orElse(false));
        if (open) {
            startupRefreshPending = false;
        }
    }

    private boolean bootstrapOpenEpoch(AsyncRuntimeState state) {
        var key = new ConsumerReceiptKey(state.recoveryEpoch(), "semantic.bootstrap", "*");
        boolean newEpoch = receipts.claim(key, clock.instant());
        // Startup must also catch facts produced while the feature was disabled in the same epoch.
        if (startupRefreshPending || newEpoch) {
            dirty.mark(SemanticTaskType.VECTOR, "*");
        }
        if (newEpoch) {
            receipts.complete(key);
        }
        return true;
    }
}
