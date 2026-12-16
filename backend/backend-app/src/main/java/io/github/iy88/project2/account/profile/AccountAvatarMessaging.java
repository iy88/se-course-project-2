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
import org.springframework.core.env.PropertyResolver;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes and consumes committed avatar cleanup tasks owned by the account profile capability.
 * The scheduled publisher poll is recovery for retries and notifications lost while disconnected.
 */
public class AccountAvatarMessaging implements AutoCloseable {
    record Limits(int publishBatch, int consumerConcurrency, int consumerPrefetch, int publishConfirmTimeoutMs,
            int publishScanIntervalMs) {
        Limits {
            requireRange("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH", publishBatch, 100);
            requireRange("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", consumerConcurrency, 64);
            requireRange("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", consumerPrefetch, 64);
            requireRange("ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", publishConfirmTimeoutMs, 60_000);
            requireRange("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS", publishScanIntervalMs, 3_600_000);
        }

        static Limits from(PropertyResolver environment) {
            return new Limits(
                    integer(environment, "ACCOUNT_AVATAR_MQ_PUBLISH_BATCH"),
                    integer(environment, "ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY"),
                    integer(environment, "ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH"),
                    integer(environment, "ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS"),
                    integer(environment, "ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS"));
        }

        static Limits defaults() {
            return new Limits(10, 1, 1, 3_000, 1_000);
        }

        Duration publishConfirmTimeout() {
            return Duration.ofMillis(publishConfirmTimeoutMs);
        }

        private static int integer(PropertyResolver environment, String key) {
            String value = environment.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " must be configured");
            }
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException(key + " must be an integer", invalid);
            }
        }

        private static void requireRange(String key, int value, int maximum) {
            if (value < 1 || value > maximum) {
                throw new IllegalArgumentException(key + " must be from 1 to " + maximum);
            }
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
