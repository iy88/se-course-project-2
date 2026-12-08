package io.github.iy88.project2.rabbitmq;

import java.util.UUID;
import java.util.function.Function;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import org.springframework.amqp.core.AcknowledgeMode;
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
            try {
                String messageId = message.getMessageProperties().getMessageId();
                var received = new ReceivedMessage(UUID.fromString(messageId),
                        Boolean.TRUE.equals(message.getMessageProperties().isRedelivered()), message.getBody());
                switch (work.apply(received)) {
                    case DEFERRED -> channel.basicNack(deliveryTag, false, true);
                    case PROCESSED, DUPLICATE, STALE -> channel.basicAck(deliveryTag, false);
                }
            } catch (IllegalArgumentException invalid) {
                // A malformed envelope can never become receivable on retry.
                channel.basicAck(deliveryTag, false);
            } catch (Exception failure) {
                channel.basicNack(deliveryTag, false, true);
            }
        });
        return container;
    }
}
