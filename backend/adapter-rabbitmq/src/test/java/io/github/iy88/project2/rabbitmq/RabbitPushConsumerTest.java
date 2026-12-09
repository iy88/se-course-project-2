package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.rabbitmq.client.Channel;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

class RabbitPushConsumerTest {

    @Test
    void configuresManualBoundedConsumptionAndSettlesEachDelivery() throws Exception {
        var disposition = new AtomicReference<>(DeliveryDisposition.PROCESSED);
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        var container = consumer.container("account.email", 2, 3, message -> disposition.get());
        try {
            assertThat(container.getQueueNames()).containsExactly("account.email");
            assertThat(container.getAcknowledgeMode()).isEqualTo(AcknowledgeMode.MANUAL);

            var listener = (ChannelAwareMessageListener) container.getMessageListener();
            var channel = mock(Channel.class);
            listener.onMessage(message("1", UUID.randomUUID().toString()), channel);
            verify(channel).basicAck(1, false);

            disposition.set(DeliveryDisposition.DEFERRED);
            listener.onMessage(message("2", UUID.randomUUID().toString()), channel);
            verify(channel).basicNack(2, false, true);

            listener.onMessage(message("3", "not-a-uuid"), channel);
            verify(channel).basicAck(3, false);
        } finally {
            container.destroy();
        }
    }

    @Test
    void rejectsInvalidConsumerSettings() {
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                consumer.container("", 1, 1, message -> DeliveryDisposition.PROCESSED)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Message message(String deliveryTag, String messageId) {
        var properties = new MessageProperties();
        properties.setDeliveryTag(Long.parseLong(deliveryTag));
        properties.setMessageId(messageId);
        return new Message("payload".getBytes(StandardCharsets.UTF_8), properties);
    }
}
