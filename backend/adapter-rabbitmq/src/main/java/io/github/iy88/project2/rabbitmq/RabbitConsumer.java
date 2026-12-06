package io.github.iy88.project2.rabbitmq;

import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

public final class RabbitConsumer {

    private final ConnectionFactory connectionFactory;

    public RabbitConsumer(ConnectionFactory connectionFactory) {
        this.connectionFactory = connectionFactory;
    }

    public void consumeOne(String queue, Duration timeout, Consumer<ReceivedMessage> work)
            throws IOException, TimeoutException, InterruptedException {
        var completed = new CompletableFuture<Void>();
        try (var connection = connectionFactory.newConnection(); var channel = connection.createChannel()) {
            channel.basicQos(1);
            channel.basicConsume(queue, false, (consumerTag, delivery) -> {
                try {
                    var properties = delivery.getProperties();
                    String messageId = properties.getMessageId();
                    work.accept(new ReceivedMessage(
                            messageId == null ? null : UUID.fromString(messageId),
                            delivery.getEnvelope().isRedeliver(),
                            delivery.getBody()));
                    channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
                    completed.complete(null);
                } catch (Throwable failure) {
                    // The transaction owner closes the channel unless work returns successfully.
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
