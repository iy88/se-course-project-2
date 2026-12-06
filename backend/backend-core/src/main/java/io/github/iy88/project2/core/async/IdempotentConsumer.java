package io.github.iy88.project2.core.async;

import java.time.Instant;
import java.util.Objects;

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

    public DeliveryDisposition consumeOnce(MessageEnvelope envelope, String consumerName, String scopeKey,
            Instant now, ConsumerWork work) {
        return transactions.inTransaction(() -> {
            AsyncRuntimeState state = runtimeState.current()
                    .orElseThrow(() -> new IllegalStateException("Async runtime state is not initialized"));
            if (state.gateState() != AsyncRuntimeState.GateState.OPEN
                    || !state.recoveryEpoch().equals(envelope.recoveryEpoch())) {
                return DeliveryDisposition.STALE;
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
}
