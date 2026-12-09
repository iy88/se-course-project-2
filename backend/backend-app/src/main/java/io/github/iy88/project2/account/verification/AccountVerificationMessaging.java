package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;

public class AccountVerificationMessaging implements AutoCloseable {
    private final AccountVerificationOutbox outbox;
    private final AccountVerificationStore store;
    private final AccountVerificationDelivery delivery;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final Clock clock;
    private final AccountVerificationSettings verificationSettings;
    private final AccountVerificationRuntimeSettings runtimeSettings;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final OutboxPublisher publisher;
    private final RabbitPushConsumer consumer;
    private SimpleMessageListenerContainer container;

    public AccountVerificationMessaging(AccountVerificationOutbox outbox, AccountVerificationStore store,
            AccountVerificationDelivery delivery, CachingConnectionFactory publishConnection,
            CachingConnectionFactory consumeConnection, Clock clock, AccountVerificationSettings verificationSettings,
            AccountVerificationRuntimeSettings runtimeSettings) {
        this.outbox = outbox;
        this.store = store;
        this.delivery = delivery;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        this.clock = clock;
        this.verificationSettings = verificationSettings;
        this.runtimeSettings = runtimeSettings;
        publisher = new OutboxPublisher(outbox.store(),
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection),
                        runtimeSettings.publishConfirmTimeout()), codec);
        consumer = new RabbitPushConsumer(consumeConnection);
    }

    @Scheduled(fixedDelayString = "#{@accountVerificationRuntimeSettings.publishScanIntervalMs()}",
            scheduler = "accountVerificationScheduler")
    void publishDue() {
        // Recovery for retries and notifications missed while the listener was disconnected.
        publishImmediately();
    }

    public synchronized void publishImmediately() {
        var epoch = outbox.openEpoch();
        if (epoch.isEmpty()) {
            return;
        }
        try {
            publisher.publishDue(epoch.get(), AccountVerificationOutbox.ROUTE, runtimeSettings.publishBatch(),
                    clock.instant());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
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

    @Scheduled(fixedDelayString = "#{@accountVerificationRuntimeSettings.cleanupIntervalMs()}",
            scheduler = "accountVerificationScheduler")
    void cleanup() {
        store.cleanExpired(clock.instant(), verificationSettings.expiredVerificationRetention());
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
