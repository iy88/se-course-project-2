package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessagePublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class OutboxPublisher {

    public record BatchResult(int published, int retried) {}

    private final OutboxStore outbox;
    private final MessagePublisher publisher;
    private final MessageEnvelopeCodec codec;
    private final Duration initialRetry;
    private final Duration maximumRetry;
    private final OutboxOwnership ownership;

    public OutboxPublisher(OutboxStore outbox, MessagePublisher publisher, MessageEnvelopeCodec codec) {
        this(outbox, publisher, codec, Duration.ofSeconds(1), Duration.ofMinutes(1),
                OutboxOwnership.unrestricted());
    }

    public OutboxPublisher(OutboxStore outbox, MessagePublisher publisher, MessageEnvelopeCodec codec,
            OutboxOwnership ownership) {
        this(outbox, publisher, codec, Duration.ofSeconds(1), Duration.ofMinutes(1), ownership);
    }

    public OutboxPublisher(OutboxStore outbox, MessagePublisher publisher, MessageEnvelopeCodec codec,
            Duration initialRetry, Duration maximumRetry) {
        this(outbox, publisher, codec, initialRetry, maximumRetry, OutboxOwnership.unrestricted());
    }

    public OutboxPublisher(OutboxStore outbox, MessagePublisher publisher, MessageEnvelopeCodec codec,
            Duration initialRetry, Duration maximumRetry, OutboxOwnership ownership) {
        this.outbox = Objects.requireNonNull(outbox);
        this.publisher = Objects.requireNonNull(publisher);
        this.codec = Objects.requireNonNull(codec);
        this.initialRetry = Objects.requireNonNull(initialRetry);
        this.maximumRetry = Objects.requireNonNull(maximumRetry);
        this.ownership = Objects.requireNonNull(ownership);
    }

    public BatchResult publishDue(UUID recoveryEpoch, int limit, Instant now) throws InterruptedException {
        ownership.requireOwned();
        return publish(outbox.due(recoveryEpoch, limit, now), recoveryEpoch, now);
    }

    public BatchResult publishDue(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now)
            throws InterruptedException {
        ownership.requireOwned();
        return publish(outbox.due(recoveryEpoch, route, limit, now), recoveryEpoch, now);
    }

    private BatchResult publish(List<OutboxRecord> records, UUID recoveryEpoch, Instant now)
            throws InterruptedException {
        int published = 0;
        int retried = 0;
        for (OutboxRecord record : records) {
            var envelope = record.envelope();
            if (!recoveryEpoch.equals(envelope.recoveryEpoch())) {
                continue;
            }
            byte[] encodedEnvelope = codec.encode(envelope);
            PublishOutcome outcome = ownership.publish(() -> publisher.publish(envelope, encodedEnvelope));
            if (outcome == PublishOutcome.CONFIRMED) {
                if (outbox.recordConfirmed(envelope.messageId(), recoveryEpoch, now)) {
                    published++;
                }
            } else if (outbox.recordFailure(envelope.messageId(), recoveryEpoch, outcome.name(),
                    now.plus(retryDelay(record.publishAttempts())))) {
                retried++;
            }
        }
        return new BatchResult(published, retried);
    }

    private Duration retryDelay(int attempts) {
        int exponent = Math.min(Math.max(attempts, 0), 20);
        long initialMillis = initialRetry.toMillis();
        long cap = maximumRetry.toMillis();
        long multiplier = 1L << exponent;
        long millis = initialMillis > cap / multiplier ? cap : initialMillis * multiplier;
        return Duration.ofMillis(Math.min(millis, cap));
    }
}
