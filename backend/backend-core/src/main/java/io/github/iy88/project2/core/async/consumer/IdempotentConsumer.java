package io.github.iy88.project2.core.async.consumer;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;

import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class IdempotentConsumer {

    @FunctionalInterface
    public interface ConsumerWork {
        void run();
    }

    private final RuntimeStateStore runtimeState;
    private final ConsumerReceiptStore receipts;
    private final TransactionRunner transactions;

    public IdempotentConsumer(RuntimeStateStore runtimeState, ConsumerReceiptStore receipts,
            TransactionRunner transactions) {
        this.runtimeState = Objects.requireNonNull(runtimeState);
        this.receipts = Objects.requireNonNull(receipts);
        this.transactions = Objects.requireNonNull(transactions);
    }

    public boolean canReceive() {
        return currentState().gateState() == AsyncRuntimeState.GateState.OPEN;
    }

    /**
     * Storage cleanup owns its durable claim and must tolerate repeated delivery. A false
     * result defers acknowledgement while a writer is active. Do not hold a receipt transaction
     * across provider I/O. Recheck the runtime epoch and gate when recording completion.
     */
    public DeliveryDisposition consumeCleanup(MessageEnvelope envelope, String consumerName, String scopeKey,
            Instant now, BooleanSupplier cleanup) {
        return consumeDurable(envelope, consumerName, scopeKey, now, cleanup);
    }

    /** Work owns an idempotent durable claim and commits it before the short receipt transaction. */
    public DeliveryDisposition consumeDurable(MessageEnvelope envelope, String consumerName, String scopeKey,
            Instant now, BooleanSupplier work) {
        AsyncRuntimeState state = currentState();
        if (!state.recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return DeliveryDisposition.STALE;
        }
        if (state.gateState() != AsyncRuntimeState.GateState.OPEN) {
            return DeliveryDisposition.DEFERRED;
        }
        if (receipts.completed(new ConsumerReceiptKey(envelope.eventOrTaskId(), consumerName, scopeKey))) {
            return DeliveryDisposition.DUPLICATE;
        }
        if (!work.getAsBoolean()) {
            return DeliveryDisposition.DEFERRED;
        }
        return consumeOnce(envelope, consumerName, scopeKey, now, () -> { });
    }

    public DeliveryDisposition consumeOnce(MessageEnvelope envelope, String consumerName, String scopeKey,
            Instant now, ConsumerWork work) {
        return transactions.inTransaction(() -> {
            AsyncRuntimeState state = currentState();
            if (!state.recoveryEpoch().equals(envelope.recoveryEpoch())) {
                return DeliveryDisposition.STALE;
            }
            if (state.gateState() != AsyncRuntimeState.GateState.OPEN) {
                return DeliveryDisposition.DEFERRED;
            }

            var key = new ConsumerReceiptKey(envelope.eventOrTaskId(), consumerName, scopeKey);
            if (!receipts.claim(key, now)) {
                return DeliveryDisposition.DUPLICATE;
            }
            work.run();
            receipts.complete(key);
            return DeliveryDisposition.PROCESSED;
        });
    }

    private AsyncRuntimeState currentState() {
        return runtimeState.current()
                .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
    }
}
