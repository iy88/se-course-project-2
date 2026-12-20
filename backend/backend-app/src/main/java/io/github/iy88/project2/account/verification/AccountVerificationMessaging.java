package io.github.iy88.project2.account.verification;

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

/** Consumes committed account verification mail tasks on the worker role. */
public class AccountVerificationMessaging implements QueueSubscriptionSource, AutoCloseable {
    private final AccountVerificationOutbox outbox;
    private final AccountVerificationDelivery delivery;
    private final CachingConnectionFactory consumeConnection;
    private final AccountVerificationRuntimeSettings runtimeSettings;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final RabbitPushConsumer consumer;
    private SimpleMessageListenerContainer container;

    public AccountVerificationMessaging(AccountVerificationOutbox outbox, AccountVerificationDelivery delivery,
            CachingConnectionFactory consumeConnection, AccountVerificationRuntimeSettings runtimeSettings) {
        this.outbox = outbox;
        this.delivery = delivery;
        this.consumeConnection = consumeConnection;
        this.runtimeSettings = runtimeSettings;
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
        container = consumer.start(AccountVerificationOutbox.QUEUE, runtimeSettings.consumerConcurrency(),
                runtimeSettings.consumerPrefetch(), this::process);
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
        try {
            return outbox.deliveryFence(envelope).orElseGet(() -> delivery.deliver(envelope.eventOrTaskId()));
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AccountVerificationMessaging.class)
                    .warn("Account verification delivery will retry");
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
