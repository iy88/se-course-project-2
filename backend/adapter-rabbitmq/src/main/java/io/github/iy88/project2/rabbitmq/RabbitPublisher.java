package io.github.iy88.project2.rabbitmq;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

public final class RabbitPublisher {

    public enum Outcome {
        CONFIRMED,
        UNROUTABLE,
        REJECTED,
        UNKNOWN
    }

    private final RabbitTemplate template;

    public RabbitPublisher(ConnectionFactory publisherConnection) {
        template = new RabbitTemplate(publisherConnection);
        template.setMandatory(true);
    }

    public Outcome publish(String exchange, String routingKey, UUID messageId, byte[] envelope, Duration timeout)
            throws InterruptedException {
        var properties = new MessageProperties();
        properties.setMessageId(messageId.toString());
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        try {
            template.send(exchange, routingKey, new Message(envelope, properties), correlation);
            var confirmation = correlation.getFuture().get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (correlation.getReturned() != null) {
                return Outcome.UNROUTABLE;
            }
            return confirmation.ack() ? Outcome.CONFIRMED : Outcome.REJECTED;
        } catch (AmqpException | ExecutionException | TimeoutException exception) {
            return Outcome.UNKNOWN;
        }
    }

    /** Opens a channel through the publishing connection to prove broker reachability. */
    public boolean isReady() {
        try {
            return Boolean.TRUE.equals(template.execute(channel -> channel != null && channel.isOpen()));
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
