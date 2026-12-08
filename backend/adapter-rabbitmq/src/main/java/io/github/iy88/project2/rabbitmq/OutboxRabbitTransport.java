package io.github.iy88.project2.rabbitmq;

import java.time.Duration;
import java.util.Objects;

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
