package io.github.iy88.project2.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.core.async.DeliveryDisposition;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxStore;
import java.time.Clock;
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
            assertThat(runtime.process(message(id, new byte[] {0}))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(message(UUID.randomUUID(), body))).isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(message(id, body))).isEqualTo(DeliveryDisposition.STALE);
            when(outbox.isCurrent(message)).thenReturn(true);
            when(delivery.deliver(event)).thenReturn(DeliveryDisposition.PROCESSED);
            assertThat(runtime.process(message(id, body))).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(delivery).deliver(event);
        }
    }

    private static GetResponse message(UUID id, byte[] body) {
        return new GetResponse(new Envelope(1, false, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY), new AMQP.BasicProperties.Builder()
                .messageId(id.toString()).build(), body, 0);
    }
}
