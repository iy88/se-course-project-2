package io.github.iy88.project2.rabbitmq;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.springframework.amqp.AmqpException;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;

public final class OutboxRabbitTransport implements MessagePublisher {

    private final RabbitPublisher publisher;
    private final Duration confirmTimeout;

    public OutboxRabbitTransport(RabbitPublisher publisher, Duration confirmTimeout) {
        this.publisher = Objects.requireNonNull(publisher);
        this.confirmTimeout = Objects.requireNonNull(confirmTimeout);
    }

    @Override
    public PublishOutcome publish(MessageEnvelope envelope, byte[] encodedEnvelope) throws InterruptedException {
        RabbitPublisher.Outcome outcome = publisher.publish(
                exchange(envelope), envelope.routingKey(), envelope.messageId(), encodedEnvelope, confirmTimeout);
        return convert(outcome);
    }

    @Override
    public List<PublishOutcome> publishBatch(List<Publication> batch, Runnable beforeSend) {
        try {
            return publisher.onChannel(() -> sendWindow(batch, beforeSend));
        } catch (AmqpException unavailable) {
            // Channel acquisition can fail before the first correlation exists.
            return Collections.nCopies(batch.size(), PublishOutcome.UNKNOWN);
        }
    }

    private List<PublishOutcome> sendWindow(List<Publication> batch, Runnable beforeSend) {
        var pending = new ArrayList<CompletableFuture<RabbitPublisher.Outcome>>(batch.size());
        try {
            for (Publication item : batch) {
                beforeSend.run();
                MessageEnvelope envelope = item.envelope();
                pending.add(publisher.send(exchange(envelope), envelope.routingKey(), envelope.messageId(),
                        item.body(), confirmTimeout));
            }
        } finally {
            // Even on ownership loss, drain previously started sends before releasing the barrier.
            CompletableFuture.allOf(pending.toArray(CompletableFuture<?>[]::new)).join();
        }
        return pending.stream().map(CompletableFuture::join).map(OutboxRabbitTransport::convert).toList();
    }

    private static PublishOutcome convert(RabbitPublisher.Outcome outcome) {
        return switch (outcome) {
            case CONFIRMED -> PublishOutcome.CONFIRMED;
            case UNROUTABLE -> PublishOutcome.UNROUTABLE;
            case REJECTED -> PublishOutcome.REJECTED;
            case UNKNOWN -> PublishOutcome.UNKNOWN;
        };
    }

    private static String exchange(MessageEnvelope envelope) {
        return switch (envelope.destination()) {
            case "identity.changed.course", "identity.changed.feedback" -> "project2.event";
            default -> envelope.destination();
        };
    }
}
