package io.github.iy88.project2.core.async.consumer;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

class IdempotentConsumerTest {

    @Test
    void commitsWorkAndReceiptOnlyOnceForDuplicateDelivery() {
        UUID epoch = UUID.randomUUID();
        var receipts = new InMemoryReceipts();
        var effects = new int[] {0};
        var consumer = new IdempotentConsumer(
                new OpenRuntime(epoch),
                receipts, directTransactions());
        var envelope = envelope(epoch);

        assertEquals(DeliveryDisposition.PROCESSED,
                consumer.consumeOnce(envelope, "fixture", "root", Instant.now(), () -> effects[0]++));
        assertEquals(DeliveryDisposition.DUPLICATE,
                consumer.consumeOnce(envelope, "fixture", "root", Instant.now(), () -> effects[0]++));
        assertEquals(1, effects[0]);
    }

    @Test
    void acknowledgesRestoreMessagesWithoutRunningTheirEffect() {
        UUID currentEpoch = UUID.randomUUID();
        var consumer = new IdempotentConsumer(
                new OpenRuntime(currentEpoch),
                new InMemoryReceipts(), directTransactions());

        assertEquals(DeliveryDisposition.STALE,
                consumer.consumeOnce(envelope(UUID.randomUUID()), "fixture", "root", Instant.now(), () -> {
                    throw new AssertionError("stale effect ran");
                }));
    }

    @Test
    void cleanupRunsOutsideReceiptTransactionAndDefersUntilWriterFinishes() {
        UUID epoch = UUID.randomUUID();
        var receipts = new InMemoryReceipts();
        var transactions = new TransactionRunner() {
            private boolean active;

            @Override
            public <T> T inTransaction(Supplier<T> work) {
                active = true;
                try {
                    return work.get();
                } finally {
                    active = false;
                }
            }
        };
        var consumer = new IdempotentConsumer(new OpenRuntime(epoch), receipts, transactions);
        var task = envelope(epoch);
        assertEquals(DeliveryDisposition.STALE,
                consumer.consumeCleanup(envelope(UUID.randomUUID()), "cleanup", "object", Instant.now(), () -> {
                    throw new AssertionError("stale cleanup ran");
                }));
        assertEquals(DeliveryDisposition.DEFERRED,
                consumer.consumeCleanup(task, "cleanup", "object", Instant.now(), () -> false));
        assertEquals(0, receipts.claimed.size());
        assertEquals(DeliveryDisposition.PROCESSED,
                consumer.consumeCleanup(task, "cleanup", "object", Instant.now(), () -> !transactions.active));
        assertEquals(1, receipts.claimed.size());
        assertEquals(DeliveryDisposition.DUPLICATE, consumer.consumeDurable(task, "cleanup", "object",
                Instant.now(), () -> {
                    throw new AssertionError("completed work ran again");
                }));
    }

    private record OpenRuntime(UUID epoch) implements RuntimeStateStore {
        @Override
        public Optional<AsyncRuntimeState> current() {
            return Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "topology-1"));
        }

        @Override
        public Optional<AsyncRuntimeState> lockCurrent() {
            return current();
        }
    }

    private static MessageEnvelope envelope(UUID epoch) {
        return new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "test",
                "fixture", UUID.randomUUID(), 1, UUID.randomUUID(), "project2.event",
                "fixture.test.0", 1, "fixture:" + UUID.randomUUID(), UUID.randomUUID(), null);
    }

    private static TransactionRunner directTransactions() {
        return new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
    }

    private static final class InMemoryReceipts implements ConsumerReceiptStore {

        private final Set<ConsumerReceiptKey> claimed = new HashSet<>();

        @Override
        public boolean completed(ConsumerReceiptKey key) {
            return claimed.contains(key);
        }

        @Override
        public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
            return claimed.add(key);
        }

        @Override
        public void complete(ConsumerReceiptKey key) {}
    }
}
