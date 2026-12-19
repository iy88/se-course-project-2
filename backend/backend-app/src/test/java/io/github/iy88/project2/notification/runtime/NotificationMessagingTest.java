package io.github.iy88.project2.notification.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationRoutes;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;

class NotificationMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID INTENT_ID = UUID.randomUUID();
    private static final UUID SUBJECT_ID = UUID.randomUUID();
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final NotificationInboxService inbox = mock(NotificationInboxService.class);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private NotificationMessaging messaging;

    @BeforeEach
    void setUp() {
        TransactionRunner transactions = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        when(receipts.claim(any(), any())).thenReturn(true);
        messaging = new NotificationMessaging(outbox, runtime, receipts, transactions, inbox,
                Clock.fixed(NOW, ZoneOffset.UTC), mock(CachingConnectionFactory.class),
                mock(CachingConnectionFactory.class), Duration.ofSeconds(3),
                new NotificationMessaging.Limits(20, 1, 1), mock(DataSource.class));
    }

    @Test
    void acceptsIntentIdEnvelopeAndDeliversWithDispatchNumber() {
        MessageEnvelope envelope = envelope(INTENT_ID, 1);

        DeliveryDisposition disposition = messaging.process(received(envelope));

        assertThat(disposition).isEqualTo(DeliveryDisposition.PROCESSED);
        ConsumerReceiptKey key = new ConsumerReceiptKey(INTENT_ID, NotificationInboxService.CONSUMER_NAME,
                NotificationInboxService.SCOPE_KEY);
        verify(receipts).claim(key, NOW);
        verify(receipts).complete(key);
        verify(inbox).deliver(INTENT_ID, 1);
    }

    @Test
    void rejectsBusinessSubjectSourceIdEnvelopeWithoutConsumingIt() {
        MessageEnvelope envelope = envelope(SUBJECT_ID, 1);

        DeliveryDisposition disposition = messaging.process(received(envelope));

        assertThat(disposition).isEqualTo(DeliveryDisposition.STALE);
        verify(receipts, never()).claim(any(), any());
        verifyNoInteractions(inbox);
    }

    @Test
    void recordsFailureAgainstTheFailedEnvelopeDispatchNumber() {
        when(inbox.recordFailure(any(), anyInt(), any(), any())).thenReturn(true);
        doThrow(new IllegalStateException("boom")).when(inbox).deliver(INTENT_ID, 2);
        MessageEnvelope envelope = envelope(INTENT_ID, 2);

        DeliveryDisposition disposition = messaging.process(received(envelope));

        assertThat(disposition).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(inbox).recordFailure(INTENT_ID, 2, "NOTIFICATION_DELIVERY_FAILED", envelope.messageId());
        verify(receipts, never()).complete(any());
    }

    @Test
    void staleAndFailedIntentReplaysAreAcknowledgedWithoutRecordingAnotherFailure() {
        doThrow(new NotificationInboxService.StaleDispatchException(INTENT_ID, 1, 2))
                .when(inbox).deliver(INTENT_ID, 1);
        assertThat(messaging.process(received(envelope(INTENT_ID, 1)))).isEqualTo(DeliveryDisposition.STALE);

        doThrow(new NotificationInboxService.FailedIntentException(INTENT_ID))
                .when(inbox).deliver(INTENT_ID, 4);
        assertThat(messaging.process(received(envelope(INTENT_ID, 4)))).isEqualTo(DeliveryDisposition.STALE);
        verify(inbox, never()).recordFailure(any(), anyInt(), any(), any());
    }

    @Test
    void messagingConfigurationRequiresRabbitBrokerConfiguration() {
        var config = new NotificationMessagingConfiguration();
        assertThatThrownBy(() -> config.notificationMessaging(mock(OutboxStore.class),
                mock(RuntimeStateStore.class), mock(ConsumerReceiptStore.class), mock(TransactionRunner.class),
                mock(NotificationInboxService.class), Clock.systemUTC(), new MockEnvironment(),
                mock(DataSource.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
    }

    private MessageEnvelope envelope(UUID sourceId, int dispatchNo) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                NotificationRoutes.SCHEMA_VERSION, NotificationRoutes.PRODUCER, NotificationRoutes.SOURCE_TYPE,
                sourceId, 1, INTENT_ID, NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY,
                dispatchNo, INTENT_ID.toString(), null, null);
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }
}
