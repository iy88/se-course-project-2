package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.PropertyResolver;

/**
 * Consumes committed avatar cleanup tasks on the worker role. The account maintenance job only
 * re-registers due rows into the outbox; object deletion belongs to this consumer.
 */
public class AccountAvatarMessaging implements QueueSubscriptionSource, AutoCloseable {
    record Limits(int consumerConcurrency, int consumerPrefetch) {
        Limits {
            requireRange("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", consumerConcurrency, 64);
            requireRange("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", consumerPrefetch, 64);
        }

        static Limits from(PropertyResolver environment) {
            return new Limits(
                    integer(environment, "ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY"),
                    integer(environment, "ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH"));
        }

        static Limits defaults() {
            return new Limits(1, 1);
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
    private final CachingConnectionFactory consumeConnection;
    private final Limits limits;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final RabbitPushConsumer consumer;
    private SimpleMessageListenerContainer container;

    public AccountAvatarMessaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            CachingConnectionFactory consumeConnection, Limits limits) {
        this.tasks = tasks;
        this.cleanup = cleanup;
        this.consumeConnection = consumeConnection;
        this.limits = limits;
        consumer = new RabbitPushConsumer(consumeConnection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        startConsumer();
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

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return consumer.queueSubscriptions();
    }

    @Override
    public synchronized void close() {
        if (container != null) {
            container.stop();
            container.destroy();
            container = null;
        }
        consumeConnection.destroy();
    }
}
