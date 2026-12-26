package io.github.iy88.project2.core.async.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class OutboxPublishLauncherTest {
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final OutboxRoute ROUTE_A = new OutboxRoute("project2.task", "qa.index.write");
    private static final OutboxRoute ROUTE_B = new OutboxRoute("project2.task", "qa.index.cleanup");
    private static final MessageEnvelopeCodec CODEC = new MessageEnvelopeCodec();

    @Test
    void doesNotDequeueEmptyOrDelayedRoutes() {
        var store = new MemoryOutboxStore();
        var current = store.enqueue(EPOCH, ROUTE_A, Instant.now().minusSeconds(1));
        var future = store.enqueue(EPOCH, ROUTE_B, Instant.now().plusSeconds(3600));
        try (var launcher = launcher(store, (envelope, bytes) -> PublishOutcome.CONFIRMED,
                new AtomicReference<>(open()), ROUTE_A, ROUTE_B, new OutboxRoute("other", "missing"))) {
            launcher.recoverNow();
            launcher.recoverNow();
        }
        assertThat(store.confirmed()).containsExactly(current);
        assertThat(store.pending()).containsExactly(future);
        assertThat(store.dequeueCalls()).isEqualTo(1);
    }

    @Test
    void armsForTheEarliestPendingRecordWhenTheNotificationIsForAFutureDue() throws Exception {
        var store = new MemoryOutboxStore();
        Instant due = Instant.now().plusMillis(120);
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, due);
        var delivered = new CopyOnWriteArrayList<UUID>();
        var latch = new CountDownLatch(1);
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            latch.countDown();
            return PublishOutcome.CONFIRMED;
        };
        try (var launcher = launcher(store, transport, new AtomicReference<>(open()), ROUTE_A)) {
            launcher.start();
            launcher.signalChanged();
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(delivered).containsExactly(messageId);
            awaitState(store, () -> store.confirmed().contains(messageId));
            assertThat(store.confirmed()).containsExactly(messageId);
        }
    }

    @Test
    void rearmsForAFutureRetryAfterAPublishFailure() throws Exception {
        var store = new MemoryOutboxStore();
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        var attempts = new AtomicInteger();
        var retried = new CountDownLatch(1);
        MessagePublisher transport = (envelope, body) -> {
            if (attempts.incrementAndGet() == 1) {
                return PublishOutcome.UNROUTABLE;
            }
            retried.countDown();
            return PublishOutcome.CONFIRMED;
        };
        var publisher = new OutboxPublisher(store, transport, CODEC, Duration.ofMillis(40),
                Duration.ofMillis(100));
        var runtime = new AtomicReference<>(open());
        try (var launcher = new OutboxPublishLauncher(store, publisher, runtimeStore(runtime),
                Clock.systemUTC(), List.of(ROUTE_A), 20)) {
            launcher.start();
            assertThat(retried.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(attempts).hasValue(2);
            awaitState(store, () -> store.confirmed().contains(messageId));
            assertThat(store.confirmed()).containsExactly(messageId);
        }
    }

    @Test
    void scheduledRecoveryRespectsTheFenceAndLaterPublishesWhenOpen() throws Exception {
        var store = new MemoryOutboxStore();
        var runtime = new AtomicReference<>(new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1"));
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        try (var launcher = launcher(store, transport, runtime, ROUTE_A)) {
            launcher.start();
            launcher.recoverNow();
            assertThat(delivered).isEmpty();
            runtime.set(open());
            launcher.recoverNow();
            assertThat(delivered).containsExactly(messageId);
        }
    }

    @Test
    void publishesOnlyOwnedRoutesAndIgnoresOtherCommittedRoutes() throws Exception {
        var store = new MemoryOutboxStore();
        UUID owned = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        UUID foreign = store.enqueue(EPOCH, ROUTE_B, Instant.now());
        var delivered = new CopyOnWriteArrayList<UUID>();
        var latch = new CountDownLatch(1);
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            latch.countDown();
            return PublishOutcome.CONFIRMED;
        };
        try (var launcher = launcher(store, transport, new AtomicReference<>(open()), ROUTE_A)) {
            launcher.start();
            launcher.signalChanged();
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(delivered).containsExactly(owned);
            awaitState(store, () -> store.pending().equals(List.of(foreign)));
            assertThat(store.pending()).containsExactly(foreign);
        }
    }

    @Test
    void closeCancelsTheScheduledTimer() throws Exception {
        var store = new MemoryOutboxStore();
        store.enqueue(EPOCH, ROUTE_A, Instant.now().plusMillis(180));
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var launcher = launcher(store, transport, new AtomicReference<>(open()), ROUTE_A);
        launcher.start();
        launcher.close();
        Thread.sleep(260);
        assertThat(delivered).isEmpty();
        assertThat(store.pending()).hasSize(1);
    }

    @Test
    void stopsDequeuingAndPublishingWhenOwnershipIsLost() throws Exception {
        var store = new MemoryOutboxStore();
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var owned = new AtomicBoolean(true);
        var ownership = ownership(owned);
        var publisher = new OutboxPublisher(store, transport, CODEC, ownership);
        try (var launcher = new OutboxPublishLauncher(store, publisher,
                runtimeStore(new AtomicReference<>(open())), Clock.systemUTC(), List.of(ROUTE_A), 20, ownership)) {
            owned.set(false);
            launcher.start();
            launcher.signalChanged();
            launcher.recoverNow();
            Thread.sleep(100);
            assertThat(delivered).isEmpty();
            assertThat(store.dequeueCalls()).isZero();
            assertThat(store.headCalls()).isZero();
            assertThat(store.pending()).containsExactly(messageId);
        }
    }

    @Test
    void rejectsLateConfirmationWhenOwnershipIsLostDuringBrokerPublish() throws Exception {
        var store = new MemoryOutboxStore();
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        var owned = new AtomicBoolean(true);
        var ownership = ownership(owned);
        MessagePublisher transport = (envelope, body) -> {
            owned.set(false);
            return PublishOutcome.CONFIRMED;
        };
        var publisher = new OutboxPublisher(store, transport, CODEC, ownership);
        try (var launcher = new OutboxPublishLauncher(store, publisher,
                runtimeStore(new AtomicReference<>(open())), Clock.systemUTC(), List.of(ROUTE_A), 20, ownership)) {
            launcher.recoverNow();
            assertThat(store.confirmed()).isEmpty();
            assertThat(store.pending()).containsExactly(messageId);
        }
    }

    @Test
    void burstOfSignalsIsCoalescedIntoOneTimerDelivery() throws Exception {
        var store = new MemoryOutboxStore();
        UUID messageId = store.enqueue(EPOCH, ROUTE_A, Instant.now());
        var delivered = new CopyOnWriteArrayList<UUID>();
        var latch = new CountDownLatch(1);
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            latch.countDown();
            return PublishOutcome.CONFIRMED;
        };
        try (var launcher = launcher(store, transport, new AtomicReference<>(open()), ROUTE_A)) {
            launcher.start();
            for (int index = 0; index < 50; index++) {
                launcher.signalChanged();
            }
            assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
            awaitState(store, () -> store.pending().isEmpty());
            Thread.sleep(80);
            assertThat(delivered).containsExactly(messageId);
            assertThat(store.pending()).isEmpty();
        }
    }

    private static void awaitState(MemoryOutboxStore store, BooleanSupplier reached) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(3);
        while (!reached.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("The outbox store did not reach the expected state in time");
            }
            Thread.sleep(5);
        }
    }

    private static OutboxPublishLauncher launcher(OutboxStore store, MessagePublisher transport,
            AtomicReference<AsyncRuntimeState> runtime, OutboxRoute... routes) {
        return new OutboxPublishLauncher(store, new OutboxPublisher(store, transport, CODEC),
                runtimeStore(runtime), Clock.systemUTC(), List.of(routes), 20);
    }

    private static RuntimeStateStore runtimeStore(AtomicReference<AsyncRuntimeState> state) {
        return new RuntimeStateStore() {
            @Override
            public Optional<AsyncRuntimeState> current() {
                return Optional.ofNullable(state.get());
            }

            @Override
            public Optional<AsyncRuntimeState> lockCurrent() {
                return current();
            }
        };
    }

    private static AsyncRuntimeState open() {
        return new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1");
    }

    private static OutboxOwnership ownership(AtomicBoolean owned) {
        return new OutboxOwnership() {
            @Override
            public void requireOwned() {
                if (!owned.get()) {
                    throw new OwnershipLostException("lost");
                }
            }

            @Override
            public <T> T inOwnedTransaction(OwnedWork<T> work) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static final class MemoryOutboxStore implements OutboxStore {
        private final Map<UUID, Stored> rows = new HashMap<>();
        private int dequeueCalls;
        private int headCalls;

        UUID enqueue(UUID recoveryEpoch, OutboxRoute route, Instant availableAt) {
            UUID messageId = UUID.randomUUID();
            UUID eventId = UUID.randomUUID();
            var envelope = new MessageEnvelope(messageId, recoveryEpoch, MessageKind.TASK, "1", "test",
                    "fixture", UUID.randomUUID(), 1, eventId, route.destination(), route.routingKey(), 1,
                    "payload-" + messageId, null, null);
            synchronized (this) {
                rows.put(messageId, new Stored(envelope, availableAt));
            }
            return messageId;
        }

        @Override
        public UUID persist(MessageIntent intent) {
            synchronized (this) {
                rows.putIfAbsent(intent.envelope().messageId(),
                        new Stored(intent.envelope(), intent.availableAt()));
            }
            return intent.envelope().messageId();
        }

        @Override
        public synchronized List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            dequeueCalls++;
            throw new UnsupportedOperationException();
        }

        @Override
        public synchronized List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now) {
            dequeueCalls++;
            return rows.values().stream()
                    .filter(row -> row.pending && row.envelope.recoveryEpoch().equals(recoveryEpoch))
                    .filter(row -> row.envelope.destination().equals(route.destination())
                            && row.envelope.routingKey().equals(route.routingKey()))
                    .filter(row -> !row.nextPublishAt.isAfter(now))
                    .sorted(Comparator.comparing((Stored row) -> row.nextPublishAt)
                            .thenComparing(row -> row.envelope.messageId()))
                    .limit(limit)
                    .map(row -> new OutboxRecord(row.envelope, row.attempts))
                    .toList();
        }

        @Override
        public synchronized Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route) {
            headCalls++;
            return rows.values().stream()
                    .filter(row -> row.pending && row.envelope.recoveryEpoch().equals(recoveryEpoch))
                    .filter(row -> row.envelope.destination().equals(route.destination())
                            && row.envelope.routingKey().equals(route.routingKey()))
                    .map(row -> row.nextPublishAt)
                    .min(Comparator.naturalOrder());
        }

        @Override
        public synchronized boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt) {
            Stored row = rows.get(messageId);
            if (row == null || !row.pending || !row.envelope.recoveryEpoch().equals(recoveryEpoch)) {
                return false;
            }
            row.pending = false;
            return true;
        }

        @Override
        public synchronized boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode,
                Instant nextPublishAt) {
            Stored row = rows.get(messageId);
            if (row == null || !row.pending || !row.envelope.recoveryEpoch().equals(recoveryEpoch)) {
                return false;
            }
            row.attempts++;
            row.nextPublishAt = nextPublishAt;
            return true;
        }

        synchronized List<UUID> confirmed() {
            return rows.values().stream()
                    .filter(row -> !row.pending)
                    .map(row -> row.envelope.messageId())
                    .toList();
        }

        synchronized List<UUID> pending() {
            return rows.values().stream()
                    .filter(row -> row.pending)
                    .map(row -> row.envelope.messageId())
                    .toList();
        }

        synchronized int headCalls() {
            return headCalls;
        }

        synchronized int dequeueCalls() {
            return dequeueCalls;
        }

        private static final class Stored {
            private final MessageEnvelope envelope;
            private Instant nextPublishAt;
            private int attempts;
            private boolean pending = true;

            private Stored(MessageEnvelope envelope, Instant nextPublishAt) {
                this.envelope = envelope;
                this.nextPublishAt = nextPublishAt;
            }
        }
    }
}
