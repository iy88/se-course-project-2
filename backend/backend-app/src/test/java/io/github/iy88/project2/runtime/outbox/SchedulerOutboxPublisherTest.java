package io.github.iy88.project2.runtime.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class SchedulerOutboxPublisherTest {
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final Instant NOW = Instant.parse("2026-12-20T08:00:00Z");

    @Test
    void startupCompensationPublishesAllTwelveRegisteredRoutesOnce() throws Exception {
        var store = new MemoryOutboxStore();
        for (OutboxRoute route : SchedulerOutboxRouteRegistry.BASELINE_ROUTES) {
            store.enqueue(route, NOW);
        }
        var delivered = new CopyOnWriteArrayList<MessageEnvelope>();
        var allDelivered = new CountDownLatch(12);
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope);
            allDelivered.countDown();
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        var connectionCleanups = new AtomicInteger();
        SchedulerOutboxPublisher publisher = newPublisher(store, new MutableClock(NOW),
                notifications.factory(), transport, new SchedulerOutboxSettings(20, 3_000, 0),
                connectionCleanups::incrementAndGet);
        try (publisher) {
            publisher.start();
            publisher.start();
            assertThat(allDelivered.await(4, TimeUnit.SECONDS)).isTrue();
            await(() -> store.pending().isEmpty());
            assertThat(delivered).hasSize(12);
            assertThat(delivered.stream()
                    .map(envelope -> new OutboxRoute(envelope.destination(), envelope.routingKey()))
                    .toList())
                    .containsExactlyInAnyOrderElementsOf(SchedulerOutboxRouteRegistry.BASELINE_ROUTES);
            assertThat(store.confirmed()).hasSize(12);
            assertThat(notifications.starts()).isEqualTo(1);
            assertThat(notifications.closes()).isZero();
            assertThat(connectionCleanups).hasValue(0);
        }
        assertThat(notifications.closes()).isEqualTo(1);
        assertThat(connectionCleanups).hasValue(1);
    }

    @Test
    void notificationWakesPublisherAndReconnectRecoversLostNotification() throws Exception {
        var store = new MemoryOutboxStore();
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        try (var publisher = newPublisher(store, new MutableClock(NOW), notifications.factory(), transport,
                new SchedulerOutboxSettings(20, 3_000, 0), () -> { })) {
            publisher.start();
            notifications.awaitStarted();
            UUID notified = store.enqueue(SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION, NOW);
            notifications.notifyOutbox();
            await(() -> delivered.contains(notified));
            await(() -> store.pending().isEmpty());

            UUID lost = store.enqueue(SchedulerOutboxRouteRegistry.COURSE_SEARCH, NOW);
            Thread.sleep(120);
            assertThat(delivered).doesNotContain(lost);
            assertThat(store.pending()).contains(lost);

            notifications.reconnect();
            await(() -> delivered.contains(lost));
            await(() -> store.pending().isEmpty());
            assertThat(delivered).containsExactlyInAnyOrder(notified, lost);
        }
    }

    @Test
    void periodicFallbackPublishesWhenEnabled() throws Exception {
        var store = new MemoryOutboxStore();
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        try (var publisher = newPublisher(store, new MutableClock(NOW), notifications.factory(), transport,
                new SchedulerOutboxSettings(20, 3_000, 25), () -> { })) {
            publisher.start();
            notifications.awaitStarted();
            UUID id = store.enqueue(SchedulerOutboxRouteRegistry.MATERIAL_EXTRACT, NOW);
            await(() -> delivered.contains(id));
            await(() -> store.pending().isEmpty());
            assertThat(delivered).containsExactly(id);
        }
    }

    @Test
    void unknownConfirmationStaysPendingAndRetriesTheSameMessageIdAfterBackoff() throws Exception {
        var store = new MemoryOutboxStore();
        var clock = new MutableClock(NOW);
        var published = new CopyOnWriteArrayList<MessageEnvelope>();
        var attempts = new AtomicInteger();
        MessagePublisher transport = (envelope, body) -> {
            published.add(envelope);
            return attempts.incrementAndGet() == 1 ? PublishOutcome.UNKNOWN : PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        try (var publisher = newPublisher(store, clock, notifications.factory(), transport,
                new SchedulerOutboxSettings(20, 3_000, 0), () -> { })) {
            publisher.start();
            notifications.awaitStarted();
            UUID id = store.enqueue(SchedulerOutboxRouteRegistry.NOTIFICATION_INBOX, NOW);
            notifications.notifyOutbox();
            await(() -> store.attempts(id) == 1);
            assertThat(store.pending()).contains(id);
            assertThat(store.lastErrorCode(id)).isEqualTo("UNKNOWN");
            assertThat(store.nextPublishAt(id)).isEqualTo(NOW.plusSeconds(1));
            assertThat(published).hasSize(1);
            assertThat(published.getFirst().messageId()).isEqualTo(id);

            notifications.reconnect();
            assertThat(published).hasSize(1);
            assertThat(store.pending()).contains(id);

            clock.set(NOW.plusSeconds(1));
            notifications.reconnect();
            await(() -> store.pending().isEmpty());
            assertThat(store.confirmed()).containsExactly(id);
            // The persisted counter tracks failures, not confirmed sends.
            assertThat(store.attempts(id)).isOne();
            assertThat(attempts.get()).isEqualTo(2);
            assertThat(published).hasSize(2);
            assertThat(published).extracting(MessageEnvelope::messageId).containsOnly(id);
        }
    }

    @Test
    void delayedRecordWaitsForItsAvailableTime() throws Exception {
        var store = new MemoryOutboxStore();
        var clock = new MutableClock(NOW);
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        Instant due = NOW.plusSeconds(30);
        try (var publisher = newPublisher(store, clock, notifications.factory(), transport,
                new SchedulerOutboxSettings(20, 3_000, 0), () -> { })) {
            UUID id = store.enqueue(SchedulerOutboxRouteRegistry.STATISTICS_MATERIAL_OPEN, due);
            publisher.start();
            notifications.awaitStarted();
            Thread.sleep(120);
            assertThat(delivered).doesNotContain(id);
            assertThat(store.pending()).contains(id);

            clock.set(due);
            notifications.reconnect();
            await(() -> delivered.contains(id));
            await(() -> store.pending().isEmpty());
            assertThat(delivered).containsExactly(id);
        }
    }

    @Test
    void earliestDueTimerPublishesDelayedRecordWithoutNotification() throws Exception {
        var store = new MemoryOutboxStore();
        var delivered = new CopyOnWriteArrayList<UUID>();
        var latch = new CountDownLatch(1);
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            latch.countDown();
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        try (var publisher = newPublisher(store, Clock.systemUTC(), notifications.factory(), transport,
                new SchedulerOutboxSettings(20, 3_000, 0), () -> { })) {
            UUID id = store.enqueue(SchedulerOutboxRouteRegistry.MATERIAL_CLEANUP,
                    Instant.now().plusMillis(120));
            publisher.start();
            notifications.awaitStarted();
            assertThat(latch.await(4, TimeUnit.SECONDS)).isTrue();
            assertThat(delivered).containsExactly(id);
            await(() -> store.pending().isEmpty());
        }
    }

    @Test
    void closeStopsPublishingAndClosesResourcesOnce() throws Exception {
        var store = new MemoryOutboxStore();
        var delivered = new CopyOnWriteArrayList<UUID>();
        MessagePublisher transport = (envelope, body) -> {
            delivered.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        };
        var notifications = new FakeNotifications();
        var connectionCleanups = new AtomicInteger();
        SchedulerOutboxPublisher publisher = newPublisher(store, new MutableClock(NOW),
                notifications.factory(), transport, new SchedulerOutboxSettings(20, 3_000, 20),
                connectionCleanups::incrementAndGet);
        publisher.start();
        notifications.awaitStarted();
        publisher.close();
        publisher.close();
        assertThat(notifications.starts()).isEqualTo(1);
        assertThat(notifications.closes()).isEqualTo(1);
        assertThat(connectionCleanups).hasValue(1);
        UUID id = store.enqueue(SchedulerOutboxRouteRegistry.RUNTIME_RECOVER, NOW);
        notifications.notifyOutbox();
        notifications.reconnect();
        Thread.sleep(100);
        assertThat(delivered).doesNotContain(id);
        assertThat(store.pending()).contains(id);
        publisher.start();
        assertThat(notifications.starts()).isEqualTo(1);
        Thread.sleep(60);
        assertThat(delivered).doesNotContain(id);
    }

    @Test
    void closeBeforeStartIsIdempotentAndReleasesResources() {
        var notifications = new FakeNotifications();
        var connectionCleanups = new AtomicInteger();
        SchedulerOutboxPublisher publisher = newPublisher(new MemoryOutboxStore(), new MutableClock(NOW),
                notifications.factory(), (envelope, body) -> PublishOutcome.CONFIRMED,
                new SchedulerOutboxSettings(20, 3_000, 20), connectionCleanups::incrementAndGet);
        publisher.close();
        publisher.close();
        assertThat(notifications.closes()).isEqualTo(1);
        assertThat(connectionCleanups).hasValue(1);
    }

    @Test
    void readinessRequiresListenerAndRabbitPublisherReadiness() throws Exception {
        var notifications = new FakeNotifications();
        var rabbitReady = new AtomicBoolean(false);
        var publisher = new SchedulerOutboxPublisher(new MemoryOutboxStore(), runtimeStore(),
                SchedulerOutboxRouteRegistry.baseline(), new SchedulerOutboxSettings(20, 3_000, 0),
                new MutableClock(NOW), (envelope, body) -> PublishOutcome.CONFIRMED,
                notifications.factory(), () -> { }, rabbitReady::get, OutboxOwnership.unrestricted());
        assertThat(publisher.ready()).isFalse();
        publisher.start();
        notifications.awaitStarted();
        assertThat(publisher.ready()).isFalse();
        rabbitReady.set(true);
        assertThat(publisher.ready()).isTrue();
        notifications.setReady(false);
        assertThat(publisher.ready()).isFalse();
        notifications.setReady(true);
        assertThat(publisher.ready()).isTrue();
        publisher.close();
        assertThat(publisher.ready()).isFalse();
    }

    @Test
    void stopsPublishingWhenOwnershipIsLost() throws Exception {
        var store = new MemoryOutboxStore();
        var delivered = new CopyOnWriteArrayList<UUID>();
        var owned = new AtomicBoolean(true);
        var ownership = new OutboxOwnership() {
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
        var notifications = new FakeNotifications();
        try (var publisher = newPublisher(store, new MutableClock(NOW), notifications.factory(),
                (envelope, body) -> {
                    delivered.add(envelope.messageId());
                    return PublishOutcome.CONFIRMED;
                }, new SchedulerOutboxSettings(20, 3_000, 0), () -> { }, () -> true, ownership)) {
            publisher.start();
            notifications.awaitStarted();
            UUID id = store.enqueue(SchedulerOutboxRouteRegistry.COURSE_SEARCH, NOW);
            owned.set(false);
            notifications.notifyOutbox();
            notifications.reconnect();
            Thread.sleep(120);
            assertThat(delivered).isEmpty();
            assertThat(store.pending()).contains(id);
        }
    }

    private static SchedulerOutboxPublisher newPublisher(MemoryOutboxStore store, Clock clock,
            SchedulerOutboxPublisher.NotificationSubscriptionFactory notifications,
            MessagePublisher transport, SchedulerOutboxSettings settings, Runnable connectionCleanup) {
        return newPublisher(store, clock, notifications, transport, settings, connectionCleanup,
                () -> true, OutboxOwnership.unrestricted());
    }

    private static SchedulerOutboxPublisher newPublisher(MemoryOutboxStore store, Clock clock,
            SchedulerOutboxPublisher.NotificationSubscriptionFactory notifications,
            MessagePublisher transport, SchedulerOutboxSettings settings, Runnable connectionCleanup,
            BooleanSupplier publishReady, OutboxOwnership ownership) {
        return new SchedulerOutboxPublisher(store, runtimeStore(), SchedulerOutboxRouteRegistry.baseline(),
                settings, clock, transport, notifications, connectionCleanup, publishReady, ownership);
    }

    private static RuntimeStateStore runtimeStore() {
        return new RuntimeStateStore() {
            @Override
            public Optional<AsyncRuntimeState> current() {
                return Optional.of(new AsyncRuntimeState(
                        AsyncRuntimeState.GateState.OPEN, EPOCH, "v1"));
            }

            @Override
            public Optional<AsyncRuntimeState> lockCurrent() {
                return current();
            }
        };
    }

    private static void await(BooleanSupplier reached) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(4);
        while (!reached.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("Scheduler outbox did not reach the expected state in time");
            }
            Thread.sleep(5);
        }
    }

    private static final class FakeNotifications
            implements SchedulerOutboxPublisher.NotificationSubscription {
        private final CountDownLatch started = new CountDownLatch(1);
        private final AtomicInteger startCount = new AtomicInteger();
        private final AtomicInteger closeCount = new AtomicInteger();
        private final AtomicBoolean ready = new AtomicBoolean(true);
        private volatile Runnable onNotification = () -> { };
        private volatile Runnable onListening = () -> { };

        SchedulerOutboxPublisher.NotificationSubscriptionFactory factory() {
            return (notification, listening) -> {
                onNotification = notification;
                onListening = listening;
                return this;
            };
        }

        @Override
        public void start() {
            startCount.incrementAndGet();
            started.countDown();
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }

        int starts() {
            return startCount.get();
        }

        int closes() {
            return closeCount.get();
        }

        void setReady(boolean value) {
            ready.set(value);
        }

        @Override
        public boolean isReady() {
            return ready.get();
        }

        void awaitStarted() throws InterruptedException {
            assertThat(started.await(4, TimeUnit.SECONDS)).isTrue();
        }

        void notifyOutbox() {
            onNotification.run();
        }

        void reconnect() {
            onListening.run();
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        private final ZoneId zone;

        MutableClock(Instant initial) {
            this(new AtomicReference<>(initial), ZoneOffset.UTC);
        }

        private MutableClock(AtomicReference<Instant> now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void set(Instant value) {
            now.set(value);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return zone.equals(this.zone) ? this : new MutableClock(now, zone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    private static final class MemoryOutboxStore implements OutboxStore {
        private final Map<UUID, Stored> rows = new LinkedHashMap<>();

        UUID enqueue(OutboxRoute route, Instant availableAt) {
            UUID messageId = UUID.randomUUID();
            UUID eventId = UUID.randomUUID();
            var envelope = new MessageEnvelope(messageId, EPOCH, MessageKind.TASK, "1", "scheduler-test",
                    "fixture", eventId, 1, eventId, route.destination(), route.routingKey(), 1,
                    eventId.toString(), null, null);
            synchronized (this) {
                rows.put(messageId, new Stored(envelope, availableAt));
            }
            return messageId;
        }

        @Override
        public UUID persist(MessageIntent intent) {
            var envelope = intent.envelope();
            synchronized (this) {
                rows.putIfAbsent(envelope.messageId(), new Stored(envelope, intent.availableAt()));
            }
            return envelope.messageId();
        }

        @Override
        public synchronized List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public synchronized List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit,
                Instant now) {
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
            row.lastErrorCode = errorCode;
            return true;
        }

        synchronized List<UUID> pending() {
            return rows.values().stream()
                    .filter(row -> row.pending)
                    .map(row -> row.envelope.messageId())
                    .toList();
        }

        synchronized List<UUID> confirmed() {
            return rows.values().stream()
                    .filter(row -> !row.pending)
                    .map(row -> row.envelope.messageId())
                    .toList();
        }

        synchronized int attempts(UUID messageId) {
            return rows.get(messageId).attempts;
        }

        synchronized String lastErrorCode(UUID messageId) {
            return rows.get(messageId).lastErrorCode;
        }

        synchronized Instant nextPublishAt(UUID messageId) {
            return rows.get(messageId).nextPublishAt;
        }

        private static final class Stored {
            private final MessageEnvelope envelope;
            private Instant nextPublishAt;
            private int attempts;
            private String lastErrorCode;
            private boolean pending = true;

            private Stored(MessageEnvelope envelope, Instant nextPublishAt) {
                this.envelope = envelope;
                this.nextPublishAt = nextPublishAt;
            }
        }
    }
}
