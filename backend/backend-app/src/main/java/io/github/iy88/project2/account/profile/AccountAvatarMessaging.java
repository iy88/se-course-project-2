package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes and consumes committed avatar cleanup tasks owned by the account profile capability.
 * The scheduled publisher poll is recovery for retries and notifications lost while disconnected.
 */
public class AccountAvatarMessaging implements AutoCloseable {
    record Limits(int publishBatch, int consumerConcurrency, int consumerPrefetch, int publishConfirmTimeoutMs,
            int publishScanIntervalMs) {
        Limits {
            if (publishBatch < 1 || publishBatch > 1000 || consumerConcurrency < 1 || consumerConcurrency > 64
                    || consumerPrefetch < 1 || consumerPrefetch > 64
                    || publishConfirmTimeoutMs < 1 || publishConfirmTimeoutMs > 60_000
                    || publishScanIntervalMs < 1 || publishScanIntervalMs > 3_600_000) {
                throw new IllegalArgumentException("Account avatar cleanup messaging limits are invalid");
            }
        }

        static Limits defaults() {
            return new Limits(10, 1, 1, 3_000, 1_000);
        }

        Duration publishConfirmTimeout() {
            return Duration.ofMillis(publishConfirmTimeoutMs);
        }
    }

    private final AccountAvatarCleanupTasks tasks;
    private final AccountAvatarCleanup cleanup;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final Clock clock;
    private final Limits limits;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final OutboxPublisher publisher;
    private final RabbitPushConsumer consumer;
    private SimpleMessageListenerContainer container;

    public AccountAvatarMessaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection, Clock clock,
            Limits limits) {
        this.tasks = tasks;
        this.cleanup = cleanup;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        this.clock = clock;
        this.limits = limits;
        publisher = new OutboxPublisher(tasks.store(),
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), limits.publishConfirmTimeout()), codec);
        consumer = new RabbitPushConsumer(consumeConnection);
    }

    @Scheduled(fixedDelayString = "#{@accountAvatarMessaging.publishScanIntervalMs()}",
            scheduler = "accountVerificationScheduler")
    void publishDue() {
        publishImmediately();
    }

    public synchronized void publishImmediately() {
        var epoch = tasks.openEpoch();
        if (epoch.isEmpty()) {
            return;
        }
        try {
            publisher.publishDue(epoch.get(), AccountAvatarCleanupTasks.ROUTE, limits.publishBatch(), clock.instant());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AccountAvatarMessaging.class)
                    .warn("Account avatar cleanup outbox publication will retry", failure);
        }
    }

    public synchronized void startConsumer() {
        if (container != null) {
            return;
        }
        container = consumer.start(AccountAvatarCleanupTasks.QUEUE, limits.consumerConcurrency(),
                limits.consumerPrefetch(), this::process);
    }

    DeliveryDisposition process(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!envelope.messageId().equals(message.messageId())) {
            return DeliveryDisposition.STALE;
        }
        var fence = tasks.deliveryFence(envelope);
        if (fence.isPresent()) {
            return fence.get();
        }
        try {
            return cleanup.consume(envelope.eventOrTaskId(), envelope.payloadRef(), envelope.recoveryEpoch());
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AccountAvatarMessaging.class).warn("Account avatar cleanup will retry", failure);
            return DeliveryDisposition.DEFERRED;
        }
    }

    public int publishScanIntervalMs() {
        return limits.publishScanIntervalMs();
    }

    @Override
    public synchronized void close() {
        if (container != null) {
            container.stop();
            container.destroy();
            container = null;
        }
        consumeConnection.destroy();
        publishConnection.destroy();
    }
}
