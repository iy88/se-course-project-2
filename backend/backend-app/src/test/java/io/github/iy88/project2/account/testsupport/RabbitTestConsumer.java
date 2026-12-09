package io.github.iy88.project2.account.testsupport;

import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Receives one test message without exposing a single-delivery helper in production code. */
public final class RabbitTestConsumer {
    private final ConnectionFactory connectionFactory;

    public RabbitTestConsumer(ConnectionFactory connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    public void consumeOne(String queue, Duration timeout, BooleanSupplier canReceive,
            Function<ReceivedMessage, DeliveryDisposition> work)
            throws IOException, TimeoutException, InterruptedException {
        if (!canReceive.getAsBoolean()) {
            return;
        }
        var completed = new CompletableFuture<Void>();
        try (var connection = connectionFactory.newConnection(); var channel = connection.createChannel()) {
            channel.basicQos(1);
            if (!canReceive.getAsBoolean()) {
                return;
            }
            channel.basicConsume(queue, false, (consumerTag, delivery) -> {
                try {
                    channel.basicCancel(consumerTag);
                    var properties = delivery.getProperties();
                    String messageId = properties.getMessageId();
                    var disposition = work.apply(new ReceivedMessage(
                            messageId == null ? null : UUID.fromString(messageId),
                            delivery.getEnvelope().isRedeliver(),
                            delivery.getBody()));
                    long deliveryTag = delivery.getEnvelope().getDeliveryTag();
                    switch (disposition) {
                        case DEFERRED -> channel.basicNack(deliveryTag, false, true);
                        case PROCESSED, DUPLICATE, STALE -> channel.basicAck(deliveryTag, false);
                    }
                    completed.complete(null);
                } catch (Throwable failure) {
                    completed.completeExceptionally(failure);
                }
            }, consumerTag -> completed.completeExceptionally(
                    new IllegalStateException("RabbitMQ consumer was cancelled")));
            completed.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            if (cause instanceof InterruptedException interruptedException) {
                throw interruptedException;
            }
            throw new IllegalStateException("RabbitMQ consumer work failed", cause);
        }
    }
}
