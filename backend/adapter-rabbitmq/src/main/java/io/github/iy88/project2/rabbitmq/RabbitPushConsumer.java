package io.github.iy88.project2.rabbitmq;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.rabbitmq.client.Channel;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

public final class RabbitPushConsumer {
    private final ConnectionFactory connectionFactory;

    public RabbitPushConsumer(ConnectionFactory connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    /**
     * Starts a long-lived push consumer. RabbitMQ owns delivery timing; callers only choose a
     * bounded concurrency and settle each delivery manually.
     */
    public SimpleMessageListenerContainer start(String queue, int concurrency, int prefetch,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        var container = container(queue, concurrency, prefetch, work);
        container.afterPropertiesSet();
        container.start();
        return container;
    }

    SimpleMessageListenerContainer container(String queue, int concurrency, int prefetch,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        if (queue == null || queue.isBlank() || concurrency < 1 || prefetch < 1) {
            throw new IllegalArgumentException("RabbitMQ push consumer settings are invalid");
        }
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(queue);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConcurrentConsumers(concurrency);
        container.setMaxConcurrentConsumers(concurrency);
        container.setPrefetchCount(prefetch);
        container.setMissingQueuesFatal(false);
        container.setMessageListener((ChannelAwareMessageListener) (message, channel) -> {
            long deliveryTag = message.getMessageProperties().getDeliveryTag();
            switch (process(message, work)) {
                case DEFERRED -> requeueWithBackoff(channel, deliveryTag);
                case PROCESSED, DUPLICATE, STALE -> channel.basicAck(deliveryTag, false);
            }
        });
        return container;
    }

    private static DeliveryDisposition process(Message message,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        var properties = message.getMessageProperties();
        String messageId = properties.getMessageId();
        if (messageId == null) {
            return DeliveryDisposition.STALE;
        }
        UUID id;
        try {
            id = UUID.fromString(messageId);
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        try {
            return work.apply(new ReceivedMessage(id, Boolean.TRUE.equals(properties.isRedelivered()),
                    message.getBody()));
        } catch (RuntimeException failure) {
            return DeliveryDisposition.DEFERRED;
        }
    }

    private static void requeueWithBackoff(Channel channel, long deliveryTag) throws IOException {
        // Keep the delivery unacknowledged while backing off to limit redelivery during a pause.
        try {
            TimeUnit.SECONDS.sleep(1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        channel.basicNack(deliveryTag, false, true);
    }
}
