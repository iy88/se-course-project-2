package io.github.iy88.project2.runtime.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class RecoveryDeliveryTest {
    private final UUID epoch = UUID.randomUUID();
    private final RuntimeStateStore state = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final RecoveryConsumer worker = new RecoveryConsumer(state, receipts, transactions,
            Clock.systemUTC(), events, new MockEnvironment());

    @Test
    void oneBusinessKeyPerWindowAndEpoch() {
        var first = RecoveryTrigger.intent(epoch, Instant.EPOCH, 5000);
        var repeat = RecoveryTrigger.intent(epoch, Instant.ofEpochMilli(4999), 5000);
        assertThat(first.envelope().eventOrTaskId()).isEqualTo(repeat.envelope().eventOrTaskId());
        assertThat(first.dedupeDigest()).isEqualTo(repeat.dedupeDigest())
                .isNotEqualTo(RecoveryTrigger.intent(epoch, Instant.ofEpochSecond(5), 5000).dedupeDigest())
                .isNotEqualTo(RecoveryTrigger.intent(UUID.randomUUID(), Instant.EPOCH, 5000).dedupeDigest());
    }

    @Test
    void fencedRuntimeNeitherPersistsNorAcknowledgesWork() {
        var outbox = mock(OutboxStore.class);
        prepare(AsyncRuntimeState.GateState.FENCED);
        new RecoveryTrigger(state, outbox, Clock.systemUTC(), 5000).trigger();
        verify(outbox, never()).persist(any());
        assertThat(worker.consume(delivery(epoch))).isEqualTo(DeliveryDisposition.DEFERRED);
        verify(receipts, never()).claim(any(), any());
    }

    @Test
    void staleAndDuplicateDeliveriesCannotWakeHandlers() {
        prepare(AsyncRuntimeState.GateState.OPEN);
        when(receipts.claim(any(), any())).thenReturn(true, false);
        var message = delivery(epoch);
        assertThat(worker.consume(delivery(UUID.randomUUID()))).isEqualTo(DeliveryDisposition.STALE);
        assertThat(worker.consume(new ReceivedMessage(epoch, false, message.body()))).isEqualTo(DeliveryDisposition.STALE);
        assertThat(worker.consume(message)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(worker.consume(message)).isEqualTo(DeliveryDisposition.DUPLICATE);
        verify(events).publishEvent(new RecoveryRequested(epoch));
        verifyNoMoreInteractions(events);
        verify(receipts).complete(any());
    }

    @Test
    void handlerFailureRollsBackReceiptForBrokerRedelivery() {
        prepare(AsyncRuntimeState.GateState.OPEN);
        when(receipts.claim(any(), any())).thenReturn(true);
        doThrow(new IllegalStateException("retry")).when(events).publishEvent(new RecoveryRequested(epoch));
        assertThatThrownBy(() -> worker.consume(delivery(epoch))).hasMessage("retry");
        verify(receipts, never()).complete(any());
        verify(transactions, org.mockito.Mockito.times(2)).rollback(any());
    }

    @Test
    void rejectsEnvelopesThatViolateTheRecoveryTaskContract() {
        prepare(AsyncRuntimeState.GateState.OPEN);
        var valid = RecoveryTrigger.intent(epoch, Instant.EPOCH, 5000).envelope();
        var wrongSource = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                valid.schemaVersion(), valid.producer(), valid.sourceType(), UUID.randomUUID(), 1,
                valid.eventOrTaskId(), valid.destination(), valid.routingKey(), 1, valid.payloadRef(),
                null, null);
        var wrongPayload = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                valid.schemaVersion(), valid.producer(), valid.sourceType(), valid.sourceId(), 1,
                valid.eventOrTaskId(), valid.destination(), valid.routingKey(), 1,
                UUID.randomUUID().toString(), null, null);
        var wrongVersion = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                valid.schemaVersion(), valid.producer(), valid.sourceType(), valid.sourceId(), 2,
                valid.eventOrTaskId(), valid.destination(), valid.routingKey(), 1, valid.payloadRef(),
                null, null);

        for (MessageEnvelope envelope : List.of(wrongSource, wrongPayload, wrongVersion)) {
            assertThat(worker.consume(new ReceivedMessage(envelope.messageId(), false,
                    new MessageEnvelopeCodec().encode(envelope)))).isEqualTo(DeliveryDisposition.STALE);
        }
        verifyNoInteractions(receipts, events);
    }

    private void prepare(AsyncRuntimeState.GateState gate) {
        when(state.current()).thenReturn(Optional.of(new AsyncRuntimeState(gate, epoch, "test")));
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    private static ReceivedMessage delivery(UUID epoch) {
        var envelope = RecoveryTrigger.intent(epoch, Instant.EPOCH, 5000).envelope();
        return new ReceivedMessage(envelope.messageId(), true, new MessageEnvelopeCodec().encode(envelope));
    }
}
