package io.github.iy88.project2.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.core.async.DeliveryDisposition;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.Connection;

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
            assertThat(runtime.process(message(id, new byte[] {0}))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(message(UUID.randomUUID(), body))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(message(id, body))).isEqualTo(DeliveryDisposition.STALE);
            when(outbox.isCurrent(message)).thenReturn(true);
            when(delivery.deliver(event)).thenReturn(DeliveryDisposition.PROCESSED);
            assertThat(runtime.process(message(id, body))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(delivery).deliver(event);
        }
    }

    @Test
    void dispatchesOnlyWhenGateOpenAndSettlesDeliveriesByDisposition() throws Exception {
        var outbox = mock(AccountVerificationOutbox.class);
        var store = mock(AccountVerificationStore.class);
        var persisted = mock(OutboxStore.class);
        var delivery = mock(AccountVerificationDelivery.class);
        var publisher = mock(CachingConnectionFactory.class);
        var consumer = mock(CachingConnectionFactory.class);
        var connection = mock(Connection.class);
        var channel = mock(Channel.class);
        Instant now = Instant.parse("2026-12-07T13:00:00Z");
        UUID epoch = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var envelope = valid(id, epoch);
        var message = message(id, new MessageEnvelopeCodec().encode(envelope));
        when(outbox.store()).thenReturn(persisted);
        when(outbox.openEpoch()).thenReturn(Optional.empty(), Optional.empty(), Optional.of(epoch));
        when(outbox.isCurrent(envelope)).thenReturn(true);
        when(persisted.due(epoch, 10, now)).thenReturn(List.of());
        when(consumer.createConnection()).thenReturn(connection);
        when(connection.createChannel(false)).thenReturn(channel);
        when(channel.basicGet(AccountVerificationOutbox.QUEUE, false)).thenReturn(null, message, message);
        when(delivery.deliver(id)).thenReturn(DeliveryDisposition.DEFERRED, DeliveryDisposition.PROCESSED);
        try (var runtime = new AccountVerificationMessaging(outbox, store, delivery, publisher, consumer,
                Clock.fixed(now, ZoneOffset.UTC))) {
            runtime.publishDue();
            runtime.receiveOne();
            runtime.publishDue();
            runtime.receiveOne();
            runtime.receiveOne();
            runtime.receiveOne();
            runtime.cleanup();
        }
        verify(persisted).due(epoch, 10, now);
        verify(channel).basicNack(1, false, true);
        verify(channel).basicAck(1, false);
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

    private static GetResponse message(UUID id, byte[] body) {
        return new GetResponse(new Envelope(1, false, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY), new AMQP.BasicProperties.Builder()
                .messageId(id.toString()).build(), body, 0);
    }
}
