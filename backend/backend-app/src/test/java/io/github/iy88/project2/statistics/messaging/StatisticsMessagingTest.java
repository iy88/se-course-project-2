package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.access.MaterialOpenProjectionOutbox;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.MaterialOpenProjectionWorker;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

class StatisticsMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID FACT = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final MaterialOpenProjectionWorker worker = mock(MaterialOpenProjectionWorker.class);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final TransactionRunner transactions = new TransactionRunner() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    @BeforeEach
    void openRuntime() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
    }

    @Test
    void consumesTaskOnceAndWakesProjectionAfterCompletingReceipt() {
        when(receipts.claim(any(), any())).thenReturn(true);
        MessageEnvelope envelope = validEnvelope(FACT);

        try (var messaging = messaging(transactions)) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.PROCESSED);
        }

        var key = new ConsumerReceiptKey(FACT, StatisticsMessaging.CONSUMER_NAME, StatisticsMessaging.SCOPE_KEY);
        var order = inOrder(receipts, worker);
        order.verify(receipts).claim(key, NOW);
        order.verify(worker).projectNow(FACT);
        order.verify(receipts).complete(key);
        order.verify(worker).wake();
    }

    @Test
    void committedDeliveryAcknowledgesEvenWhenWakeFails() {
        when(receipts.claim(any(), any())).thenReturn(true);
        doThrow(new IllegalStateException("executor rejected")).when(worker).wake();
        MessageEnvelope envelope = validEnvelope(FACT);

        try (var messaging = messaging(transactions)) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.PROCESSED);
        }

        verify(receipts).complete(any());
        verify(worker).projectNow(FACT);
        verify(worker).wake();
    }

    @Test
    void duplicateReceiptAcknowledgesAndStillWakesProjection() {
        when(receipts.claim(any(), any())).thenReturn(false);
        MessageEnvelope envelope = validEnvelope(FACT);

        try (var messaging = messaging(transactions)) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DUPLICATE);
        }

        verify(receipts, never()).complete(any());
        verify(worker, never()).projectNow(FACT);
        verify(worker).wake();
    }

    @Test
    void rejectsMalformedAndMismatchedTasksWithoutReceiptOrWake() {
        try (var messaging = messaging(transactions)) {
            assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false, new byte[] {0})))
                    .isEqualTo(DeliveryDisposition.STALE);

            MessageEnvelope valid = validEnvelope(FACT);
            assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false, codec.encode(valid))))
                    .isEqualTo(DeliveryDisposition.STALE);

            assertThat(messaging.process(received(new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                    "1", "material", "statistics_material_open", FACT, 1, FACT, "project2.task",
                    "material.cleanup", 1, FACT.toString(), null, null))))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(messaging.process(received(new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                    "1", "material", "statistics_material_open", UUID.randomUUID(), 1, FACT, "project2.task",
                    "statistics.material-open", 1, FACT.toString(), null, null))))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(messaging.process(received(new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                    "1", "material", "statistics_material_open", FACT, 1, FACT, "project2.task",
                    "statistics.material-open", 1, UUID.randomUUID().toString(), null, null))))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(messaging.process(received(new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.EVENT,
                    "1", "material", "statistics_material_open", FACT, 1, FACT, "project2.task",
                    "statistics.material-open", 1, FACT.toString(), null, null))))
                    .isEqualTo(DeliveryDisposition.STALE);
        }

        verifyNoInteractions(receipts, worker);
    }

    @Test
    void fencesMissingFencedAndStaleEpochDeliveries() {
        MessageEnvelope envelope = validEnvelope(FACT);
        try (var messaging = messaging(transactions)) {
            when(runtime.current()).thenReturn(Optional.empty());
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DEFERRED);

            when(runtime.current()).thenReturn(Optional.of(
                    new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DEFERRED);

            when(runtime.current()).thenReturn(Optional.of(
                    new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.STALE);
        }

        verifyNoInteractions(receipts, worker);
    }

    @Test
    void defersWithoutWakeWhenReceiptTransactionFailsOrRuntimeClosesBetweenChecks() {
        when(receipts.claim(any(), any())).thenReturn(true);
        MessageEnvelope envelope = validEnvelope(FACT);
        TransactionRunner failing = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                throw new IllegalStateException("database");
            }
        };
        try (var messaging = messaging(failing)) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DEFERRED);
        }

        when(runtime.current()).thenReturn(
                Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")),
                Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        try (var messaging = messaging(transactions)) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DEFERRED);
        }

        verify(receipts, never()).complete(any());
        verifyNoInteractions(worker);
    }

    @Test
    void projectionFailureRollsBackReceiptAndRedeliveryProjectsOnceWithoutRecoveryHint() {
        var state = new HashMap<ConsumerReceiptKey, String>();
        var transactionalReceipts = new ConsumerReceiptStore() {
            @Override
            public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
                return state.putIfAbsent(key, "PROCESSING") == null;
            }

            @Override
            public void complete(ConsumerReceiptKey key) {
                if (!"PROCESSING".equals(state.get(key))) {
                    throw new IllegalStateException("Consumer receipt claim was lost before completion");
                }
                state.put(key, "COMPLETED");
            }
        };
        var transactionalRunner = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                var snapshot = new HashMap<>(state);
                try {
                    return work.get();
                } catch (RuntimeException failure) {
                    state.clear();
                    state.putAll(snapshot);
                    throw failure;
                }
            }
        };
        var workingWorker = mock(MaterialOpenProjectionWorker.class);
        doThrow(new IllegalStateException("projection interrupted"))
                .doNothing()
                .when(workingWorker).projectNow(FACT);
        MessageEnvelope envelope = validEnvelope(FACT);
        var key = new ConsumerReceiptKey(FACT, StatisticsMessaging.CONSUMER_NAME, StatisticsMessaging.SCOPE_KEY);

        try (var messaging = new StatisticsMessaging(runtime, transactionalReceipts, transactionalRunner,
                workingWorker, Clock.fixed(NOW, ZoneOffset.UTC), mock(CachingConnectionFactory.class),
                new StatisticsMessaging.Limits(1, 1))) {
            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DEFERRED);
            assertThat(state).isEmpty();
            verify(workingWorker, never()).wake();

            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(state).containsEntry(key, "COMPLETED");
            verify(workingWorker, times(2)).projectNow(FACT);
            verify(workingWorker, times(1)).wake();

            assertThat(messaging.process(received(envelope))).isEqualTo(DeliveryDisposition.DUPLICATE);
            assertThat(state).containsEntry(key, "COMPLETED");
            verify(workingWorker, times(2)).projectNow(FACT);
        }
    }

    private StatisticsMessaging messaging(TransactionRunner runner) {
        return new StatisticsMessaging(runtime, receipts, runner, worker, Clock.fixed(NOW, ZoneOffset.UTC),
                mock(CachingConnectionFactory.class), new StatisticsMessaging.Limits(1, 1));
    }

    private static MessageEnvelope validEnvelope(UUID factId) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                MaterialOpenProjectionOutbox.SCHEMA_VERSION, MaterialOpenProjectionOutbox.PRODUCER,
                MaterialOpenProjectionOutbox.SOURCE_TYPE, factId, 1, factId,
                MaterialOpenProjectionOutbox.EXCHANGE, MaterialOpenProjectionOutbox.ROUTING_KEY, 1,
                factId.toString(), null, null);
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }
}
