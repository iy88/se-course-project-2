package io.github.iy88.project2.rabbitmq;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
        try {
            return send(exchange, routingKey, messageId, envelope, timeout).get();
        } catch (ExecutionException failure) {
            return Outcome.UNKNOWN;
        }
    }

    <T> T onChannel(Supplier<T> work) {
        return template.invoke(operations -> work.get());
    }

    CompletableFuture<Outcome> send(String exchange, String routingKey, UUID messageId, byte[] envelope,
            Duration timeout) {
        var properties = new MessageProperties();
        properties.setMessageId(messageId.toString());
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        try {
            template.send(exchange, routingKey, new Message(envelope, properties), correlation);
            return confirmation(correlation, timeout);
        } catch (AmqpException failure) {
            return CompletableFuture.completedFuture(Outcome.UNKNOWN);
        }
    }

    static CompletableFuture<Outcome> confirmation(CorrelationData correlation, Duration timeout) {
        // Bound each send independently without completing Spring's own correlation future.
        return correlation.getFuture().handle((confirmation, failure) -> {
            if (failure != null || confirmation == null) {
                return Outcome.UNKNOWN;
            }
            if (correlation.getReturned() != null) {
                return Outcome.UNROUTABLE;
            }
            return confirmation.ack() ? Outcome.CONFIRMED : Outcome.REJECTED;
        }).completeOnTimeout(Outcome.UNKNOWN, timeout.toNanos(), TimeUnit.NANOSECONDS);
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
