package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

class AccountVerificationMessagingTest {
    @Test
    void consumesOnlyCurrentVerificationReferencesMatchingTransportId() {
        var outbox = mock(AccountVerificationOutbox.class);
        when(outbox.store()).thenReturn(mock(OutboxStore.class));
        var delivery = mock(AccountVerificationDelivery.class);
        var publisher = mock(CachingConnectionFactory.class);
        var consumer = mock(CachingConnectionFactory.class);
        var event = UUID.randomUUID();
        var id = UUID.randomUUID();
        var message = new MessageEnvelope(id, UUID.randomUUID(), MessageKind.TASK, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, event, 1, event, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, event.toString(), null, null);
        byte[] body = new MessageEnvelopeCodec().encode(message);
        try (var runtime = new AccountVerificationMessaging(outbox, mock(AccountVerificationStore.class), delivery,
                publisher, consumer, Clock.systemUTC())) {
            assertThat(runtime.process(new ReceivedMessage(id, false, new byte[] {0})))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(new ReceivedMessage(UUID.randomUUID(), false, body)))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(new ReceivedMessage(id, false, body))).isEqualTo(DeliveryDisposition.STALE);
            when(outbox.isCurrent(message)).thenReturn(true);
            when(delivery.deliver(event)).thenReturn(DeliveryDisposition.PROCESSED);
            assertThat(runtime.process(new ReceivedMessage(id, false, body)))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(delivery).deliver(event);
        }
    }

    @Test
    void publishesOnlyWhenGateOpenAndCleansExpiredVerifications() throws Exception {
        var outbox = mock(AccountVerificationOutbox.class);
        var store = mock(AccountVerificationStore.class);
        var persisted = mock(OutboxStore.class);
        var publisher = mock(CachingConnectionFactory.class);
        var consumer = mock(CachingConnectionFactory.class);
        Instant now = Instant.parse("2026-12-07T13:00:00Z");
        UUID epoch = UUID.randomUUID();
        when(outbox.store()).thenReturn(persisted);
        when(outbox.openEpoch()).thenReturn(Optional.empty(), Optional.of(epoch));
        when(persisted.due(epoch, 10, now)).thenReturn(List.of());
        try (var runtime = new AccountVerificationMessaging(outbox, store, mock(AccountVerificationDelivery.class),
                publisher, consumer,
                Clock.fixed(now, ZoneOffset.UTC))) {
            runtime.publishDue();
            runtime.publishDue();
            runtime.cleanup();
        }
        verify(persisted).due(epoch, 10, now);
        verify(store).cleanExpired(now);
    }

    @Test
    void validatesReferenceShapeAndFencesAnOldRecoveryEpoch() {
        var outbox = mock(AccountVerificationOutbox.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        doReturn(Optional.of(epoch)).when(outbox).openEpoch();
        assertThat(outbox.isCurrent(valid(id, epoch))).isTrue();
        assertThat(outbox.isCurrent(valid(id, UUID.randomUUID()))).isFalse();
        assertThat(outbox.isCurrent(new MessageEnvelope(id, epoch, MessageKind.EVENT, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, id, 1, id, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, id.toString(), null, null))).isFalse();
        assertThat(outbox.isCurrent(new MessageEnvelope(id, epoch, MessageKind.TASK, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, id, 1, id, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, UUID.randomUUID().toString(), null, null))).isFalse();
    }

    private static MessageEnvelope valid(UUID id, UUID epoch) {
        return new MessageEnvelope(id, epoch, MessageKind.TASK, "1", "account", AccountVerificationOutbox.EVENT_TYPE,
                id, 1, id, AccountVerificationOutbox.EXCHANGE, AccountVerificationOutbox.ROUTING_KEY, 1,
                id.toString(), null, null);
    }

}
