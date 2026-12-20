package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

class QuestionActivityMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER_EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID EVENT = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID OTHER_EVENT = UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000020");
    private static final UUID OTHER_SESSION = UUID.fromString("00000000-0000-4000-8000-000000000021");
    private static final ConsumerReceiptKey RECEIPT_KEY = new ConsumerReceiptKey(EVENT,
            QuestionActivityMessaging.CONSUMER_NAME, QuestionActivityMessaging.SCOPE_KEY);

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final QuestionActivityPort facts = mock(QuestionActivityPort.class);
    private final QuestionActivityProjector projector = mock(QuestionActivityProjector.class);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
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
    void processesValidEventOnceAndReportsRedeliveryAsDuplicate() {
        var events = new ArrayList<String>();
        var store = new TransactionalReceiptStore(events);
        var ask = ask(EVENT, SESSION);
        when(facts.read(EVENT)).thenAnswer(invocation -> {
            assertThat(store.state(RECEIPT_KEY)).isEqualTo("PROCESSING");
            events.add("facts.read");
            return ask;
        });
        when(projector.consume(ask)).thenAnswer(invocation -> {
            assertThat(store.state(RECEIPT_KEY)).isEqualTo("PROCESSING");
            events.add("projector.consume");
            return true;
        });
        var messaging = messaging(store, transactionalRunner(store), 1);
        var message = received(validEnvelope());

        assertThat(messaging.process(message, 0)).isEqualTo(DeliveryDisposition.PROCESSED);

        assertThat(events).containsExactly("claim", "facts.read", "projector.consume", "complete");
        assertThat(store.claimTimes()).containsOnlyKeys(RECEIPT_KEY);
        assertThat(store.claimTimes().get(RECEIPT_KEY)).isEqualTo(NOW);
        assertThat(store.state(RECEIPT_KEY)).isEqualTo("COMPLETED");

        assertThat(messaging.process(message, 0)).isEqualTo(DeliveryDisposition.DUPLICATE);

        assertThat(events).containsExactly("claim", "facts.read", "projector.consume", "complete", "claim");
        assertThat(store.state(RECEIPT_KEY)).isEqualTo("COMPLETED");
        verify(facts, times(1)).read(EVENT);
        verify(projector, times(1)).consume(ask);
    }

    @Test
    void projectionFailureRollsBackReceiptAndRedeliveryProjectsOnce() {
        var events = new ArrayList<String>();
        var store = new TransactionalReceiptStore(events);
        var ask = ask(EVENT, SESSION);
        when(facts.read(EVENT)).thenReturn(ask);
        doThrow(new IllegalStateException("projection interrupted"))
                .doReturn(true)
                .when(projector).consume(ask);
        var messaging = messaging(store, transactionalRunner(store), 1);
        var message = received(validEnvelope());

        assertThat(messaging.process(message, 0)).isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(store.state(RECEIPT_KEY)).isNull();
        assertThat(events).containsExactly("claim");
        verify(projector, times(1)).consume(ask);

        assertThat(messaging.process(message, 0)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(store.state(RECEIPT_KEY)).isEqualTo("COMPLETED");
        assertThat(events).containsExactly("claim", "claim", "complete");
        verify(projector, times(2)).consume(ask);

        assertThat(messaging.process(message, 0)).isEqualTo(DeliveryDisposition.DUPLICATE);
        assertThat(store.state(RECEIPT_KEY)).isEqualTo("COMPLETED");
        assertThat(events).containsExactly("claim", "claim", "complete", "claim");
        verify(projector, times(2)).consume(ask);
        verify(facts, times(2)).read(EVENT);
    }

    @Test
    void rejectsInvalidDeliveriesAsStaleWithoutTouchingDependencies() {
        var messaging = messaging();
        var valid = validEnvelope();

        assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false, new byte[] {0}), 0))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false,
                "null".getBytes(StandardCharsets.UTF_8)), 0)).isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false, codec.encode(valid)), 0))
                .isEqualTo(DeliveryDisposition.STALE);

        var invalidEnvelopes = List.of(
                envelope(MessageKind.TASK, "1", "qa", "qa.question-activity", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "2", "qa", "qa.question-activity", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa-other", "qa.question-activity", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa", "qa.other", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa", "qa.question-activity", 2,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa", "qa.question-activity", 1,
                        "project2.other", QuestionActivityMessaging.routingKey(0),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa", "qa.question-activity", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(1),
                        EVENT, EVENT.toString()),
                envelope(MessageKind.EVENT, "1", "qa", "qa.question-activity", 1,
                        QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(0),
                        EVENT, OTHER_EVENT.toString()));
        for (var invalidEnvelope : invalidEnvelopes) {
            assertThat(messaging.process(received(invalidEnvelope), 0)).isEqualTo(DeliveryDisposition.STALE);
        }

        assertThat(messaging.process(received(valid), -1)).isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.process(received(valid), 1)).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(runtime, receipts, facts, projector);
    }

    @Test
    void defersWithoutReceiptWhileRuntimeStateIsUnavailable() {
        when(runtime.current()).thenReturn(Optional.empty());

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.DEFERRED);

        verify(receipts, never()).claim(any(), any());
        verify(receipts, never()).complete(any());
        verifyNoInteractions(facts, projector);
    }

    @Test
    void defersWithoutReceiptWhileGateIsFenced() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.DEFERRED);

        verify(receipts, never()).claim(any(), any());
        verify(receipts, never()).complete(any());
        verifyNoInteractions(facts, projector);
    }

    @Test
    void rejectsEnvelopeFromAnotherRecoveryEpochAsStale() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, OTHER_EPOCH, "v1")));

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.STALE);

        verify(receipts, never()).claim(any(), any());
        verify(receipts, never()).complete(any());
        verifyNoInteractions(facts, projector);
    }

    @Test
    void staysIdleWithoutFactsAndStillClosesConnection() {
        var push = mock(RabbitPushConsumer.class);
        var connection = mock(CachingConnectionFactory.class);
        var messaging = new QuestionActivityMessaging(runtime, receipts, transactions, null, projector, clock,
                connection, push, 2, new QuestionActivityMessaging.Limits(1, 1));

        messaging.start();

        verifyNoInteractions(push, runtime, receipts, connection);
        when(push.queueSubscriptions()).thenReturn(Map.of());
        assertThat(messaging.queueSubscriptions()).isEmpty();
        verify(push).queueSubscriptions();

        messaging.close();

        verify(connection).destroy();
        verifyNoMoreInteractions(connection);
        verifyNoInteractions(runtime, receipts, facts, projector);
        verify(push, never()).start(any(), anyInt(), anyInt(), any());
    }

    @Test
    void subscribesEveryShardOnceAndClosesItsContainers() {
        var push = mock(RabbitPushConsumer.class);
        var connection = mock(CachingConnectionFactory.class);
        var containers = List.of(mock(SimpleMessageListenerContainer.class),
                mock(SimpleMessageListenerContainer.class), mock(SimpleMessageListenerContainer.class));
        var snapshot = new LinkedHashMap<String, Boolean>();
        for (int shard = 0; shard < 3; shard++) {
            snapshot.put(QuestionActivityMessaging.queueName(shard), true);
            when(push.start(eq(QuestionActivityMessaging.queueName(shard)), eq(2), eq(5), any()))
                    .thenReturn(containers.get(shard));
        }
        when(push.queueSubscriptions()).thenReturn(snapshot);
        var messaging = new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector, clock,
                connection, push, 3, new QuestionActivityMessaging.Limits(2, 5));

        assertThat(messaging.shardCount()).isEqualTo(3);
        assertThat(messaging.limits()).isEqualTo(new QuestionActivityMessaging.Limits(2, 5));

        messaging.start();
        messaging.start();

        verify(push).start(eq(QuestionActivityMessaging.queueName(0)), eq(2), eq(5), any());
        verify(push).start(eq(QuestionActivityMessaging.queueName(1)), eq(2), eq(5), any());
        verify(push).start(eq(QuestionActivityMessaging.queueName(2)), eq(2), eq(5), any());
        verify(push, times(3)).start(any(), anyInt(), anyInt(), any());
        assertThat(messaging.queueSubscriptions()).isSameAs(snapshot);
        verify(push, times(1)).queueSubscriptions();

        messaging.close();

        var order = inOrder(containers.get(0), containers.get(1), containers.get(2), connection);
        for (var container : containers) {
            order.verify(container).stop();
            order.verify(container).destroy();
        }
        order.verify(connection).destroy();
        verifyNoMoreInteractions(connection);
        verifyNoInteractions(runtime, receipts, facts, projector);
    }

    @Test
    void bindsEachShardCallbackToItsOwnRoutingKey() {
        var push = mock(RabbitPushConsumer.class);
        var connection = mock(CachingConnectionFactory.class);
        when(push.start(any(), anyInt(), anyInt(), any()))
                .thenReturn(mock(SimpleMessageListenerContainer.class));
        var messaging = new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector, clock,
                connection, push, 2, new QuestionActivityMessaging.Limits(1, 1));
        ArgumentCaptor<Function<ReceivedMessage, DeliveryDisposition>> callbacks = ArgumentCaptor.captor();
        messaging.start();
        verify(push, times(2)).start(any(), anyInt(), anyInt(), callbacks.capture());

        var ask = ask(EVENT, SESSION);
        when(receipts.claim(any(), any())).thenReturn(true);
        when(facts.read(EVENT)).thenReturn(ask);
        var messageForShardOne = received(envelopeForShard(1, EVENT));

        assertThat(callbacks.getAllValues().get(0).apply(messageForShardOne))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(callbacks.getAllValues().get(1).apply(messageForShardOne))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        verify(receipts, times(1)).claim(RECEIPT_KEY, NOW);
        verify(receipts, times(1)).complete(RECEIPT_KEY);
        verify(projector, times(1)).consume(ask);
    }

    @Test
    void stopsStartedContainersWhenLaterShardSubscriptionFails() {
        var push = mock(RabbitPushConsumer.class);
        var connection = mock(CachingConnectionFactory.class);
        var first = mock(SimpleMessageListenerContainer.class);
        var failure = new IllegalStateException("broker unavailable");
        when(push.start(eq(QuestionActivityMessaging.queueName(0)), anyInt(), anyInt(), any())).thenReturn(first);
        when(push.start(eq(QuestionActivityMessaging.queueName(1)), anyInt(), anyInt(), any())).thenThrow(failure);
        var messaging = new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector, clock,
                connection, push, 3, new QuestionActivityMessaging.Limits(1, 1));

        assertThat(catchThrowable(messaging::start)).isSameAs(failure);

        var order = inOrder(first);
        order.verify(first).stop();
        order.verify(first).destroy();
        verify(push, never()).start(eq(QuestionActivityMessaging.queueName(2)), anyInt(), anyInt(), any());
        verifyNoInteractions(runtime, receipts, facts, projector);
    }

    @Test
    void defersWhenQuestionFactBelongsToAnotherSession() {
        when(receipts.claim(any(), any())).thenReturn(true);
        when(facts.read(EVENT)).thenReturn(ask(EVENT, OTHER_SESSION));

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.DEFERRED);

        verify(receipts).claim(RECEIPT_KEY, NOW);
        verify(receipts, never()).complete(any());
        verify(facts).read(EVENT);
        verifyNoInteractions(projector);
    }

    @Test
    void defersWhenQuestionFactIsMissing() {
        when(receipts.claim(any(), any())).thenReturn(true);
        when(facts.read(EVENT)).thenReturn(null);

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.DEFERRED);

        verify(receipts).claim(RECEIPT_KEY, NOW);
        verify(receipts, never()).complete(any());
        verify(facts).read(EVENT);
        verifyNoInteractions(projector);
    }

    @Test
    void defersWhenQuestionFactReferencesAnotherEvent() {
        when(receipts.claim(any(), any())).thenReturn(true);
        when(facts.read(EVENT)).thenReturn(ask(OTHER_EVENT, SESSION));

        assertThat(messaging().process(received(validEnvelope()), 0)).isEqualTo(DeliveryDisposition.DEFERRED);

        verify(receipts).claim(RECEIPT_KEY, NOW);
        verify(receipts, never()).complete(any());
        verify(facts).read(EVENT);
        verifyNoInteractions(projector);
    }

    @Test
    void validatesLimitsAndShardCount() {
        assertThatThrownBy(() -> new QuestionActivityMessaging.Limits(0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionActivityMessaging.Limits(1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionActivityMessaging.Limits(-1, -1))
                .isInstanceOf(IllegalArgumentException.class);

        var connection = mock(CachingConnectionFactory.class);
        assertThatThrownBy(() -> new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector,
                clock, connection, 0, new QuestionActivityMessaging.Limits(1, 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector,
                clock, connection, 257, new QuestionActivityMessaging.Limits(1, 1)))
                .isInstanceOf(IllegalArgumentException.class);

        try (var messaging = new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector,
                clock, connection, 256, new QuestionActivityMessaging.Limits(1, 1))) {
            assertThat(messaging.shardCount()).isEqualTo(256);
        }
    }

    @Test
    void derivesShardRoutingKeysAndQueueNames() {
        assertThat(QuestionActivityMessaging.EXCHANGE).isEqualTo("project2.event");
        assertThat(QuestionActivityMessaging.ROUTE).isEqualTo("qa.question-accepted.statistics");
        assertThat(QuestionActivityMessaging.CONSUMER_NAME).isEqualTo(QuestionActivityMessaging.ROUTE);
        assertThat(QuestionActivityMessaging.SCOPE_KEY).isEqualTo("student-questions");
        assertThat(QuestionActivityMessaging.routingKey(0)).isEqualTo("qa.question-accepted.statistics.0");
        assertThat(QuestionActivityMessaging.routingKey(255)).isEqualTo("qa.question-accepted.statistics.255");
        assertThat(QuestionActivityMessaging.queueName(0))
                .isEqualTo("project2.event.qa.question-accepted.statistics.0");
        assertThat(QuestionActivityMessaging.queueName(255))
                .isEqualTo("project2.event.qa.question-accepted.statistics.255");
        assertThatThrownBy(() -> QuestionActivityMessaging.routingKey(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QuestionActivityMessaging.routingKey(256))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QuestionActivityMessaging.queueName(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QuestionActivityMessaging.queueName(256))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private QuestionActivityMessaging messaging() {
        return new QuestionActivityMessaging(runtime, receipts, transactions, facts, projector, clock,
                mock(CachingConnectionFactory.class), 1, new QuestionActivityMessaging.Limits(1, 1));
    }

    private QuestionActivityMessaging messaging(ConsumerReceiptStore receiptStore, TransactionRunner runner,
            int shardCount) {
        return new QuestionActivityMessaging(runtime, receiptStore, runner, facts, projector, clock,
                mock(CachingConnectionFactory.class), shardCount, new QuestionActivityMessaging.Limits(1, 1));
    }

    private static TransactionRunner transactionalRunner(TransactionalReceiptStore store) {
        return new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                var snapshot = store.snapshot();
                try {
                    return work.get();
                } catch (RuntimeException failure) {
                    store.restore(snapshot);
                    throw failure;
                }
            }
        };
    }

    private static QuestionActivityPort.QuestionActivity ask(UUID eventId, UUID sessionId) {
        return new QuestionActivityPort.QuestionActivity(eventId, UUID.randomUUID(), "STUDENT", true, sessionId,
                UUID.randomUUID(), UUID.randomUUID(), null, null, null, NOW);
    }

    private static MessageEnvelope validEnvelope() {
        return envelopeForShard(0, EVENT);
    }

    private static MessageEnvelope envelopeForShard(int shard, UUID event) {
        return envelope(MessageKind.EVENT, "1", "qa", "qa.question-activity", 1,
                QuestionActivityMessaging.EXCHANGE, QuestionActivityMessaging.routingKey(shard), event,
                event.toString());
    }

    private static MessageEnvelope envelope(MessageKind kind, String schemaVersion, String producer,
            String sourceType, long sourceVersion, String destination, String routingKey, UUID eventOrTaskId,
            String payloadRef) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, kind, schemaVersion, producer, sourceType, SESSION,
                sourceVersion, eventOrTaskId, destination, routingKey, 1, payloadRef, null, null);
    }

    private static ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, new MessageEnvelopeCodec().encode(envelope));
    }

    private static final class TransactionalReceiptStore implements ConsumerReceiptStore {
        private final Map<ConsumerReceiptKey, String> states = new LinkedHashMap<>();
        private final Map<ConsumerReceiptKey, Instant> claimTimes = new LinkedHashMap<>();
        private final List<String> events;

        TransactionalReceiptStore(List<String> events) {
            this.events = events;
        }

        @Override
        public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
            events.add("claim");
            if (states.putIfAbsent(key, "PROCESSING") == null) {
                claimTimes.put(key, claimedAt);
                return true;
            }
            return false;
        }

        @Override
        public void complete(ConsumerReceiptKey key) {
            events.add("complete");
            if (!"PROCESSING".equals(states.get(key))) {
                throw new IllegalStateException("Consumer receipt claim was lost before completion");
            }
            states.put(key, "COMPLETED");
        }

        String state(ConsumerReceiptKey key) {
            return states.get(key);
        }

        Map<ConsumerReceiptKey, Instant> claimTimes() {
            return claimTimes;
        }

        Map<ConsumerReceiptKey, String> snapshot() {
            return new LinkedHashMap<>(states);
        }

        void restore(Map<ConsumerReceiptKey, String> snapshot) {
            states.clear();
            states.putAll(snapshot);
        }
    }
}
