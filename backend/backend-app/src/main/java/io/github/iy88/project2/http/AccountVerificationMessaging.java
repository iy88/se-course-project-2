package io.github.iy88.project2.http;

import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.core.async.DeliveryDisposition;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.OutboxPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.scheduling.annotation.Scheduled;

class AccountVerificationMessaging implements AutoCloseable {
    private final AccountVerificationOutbox outbox;
    private final AccountVerificationStore store;
    private final AccountVerificationDelivery delivery;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final Clock clock;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final OutboxPublisher publisher;

    AccountVerificationMessaging(AccountVerificationOutbox outbox, AccountVerificationStore store,
            AccountVerificationDelivery delivery, CachingConnectionFactory publishConnection,
            CachingConnectionFactory consumeConnection, Clock clock) {
        this.outbox = outbox;
        this.store = store;
        this.delivery = delivery;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        this.clock = clock;
        publisher = new OutboxPublisher(outbox.store(),
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), Duration.ofSeconds(3)), codec);
    }

    @Scheduled(fixedDelay = 1000, scheduler = "accountVerificationScheduler")
    void publishDue() {
        var epoch = outbox.openEpoch();
        if (epoch.isEmpty()) {
            return;
        }
        try {
            publisher.publishDue(epoch.get(), 10, clock.instant());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Scheduled(fixedDelay = 1000, scheduler = "accountVerificationScheduler")
    void receiveOne() {
        if (outbox.openEpoch().isEmpty()) {
            return;
        }
        try {
            var connection = consumeConnection.createConnection();
            try (var channel = connection.createChannel(false)) {
                var message = channel.basicGet(AccountVerificationOutbox.QUEUE, false);
                if (message != null) {
                    long tag = message.getEnvelope().getDeliveryTag();
                    try {
                        if (process(message) == DeliveryDisposition.DEFERRED) {
                            channel.basicNack(tag, false, true);
                        } else {
                            channel.basicAck(tag, false);
                        }
                    } catch (RuntimeException failure) {
                        channel.basicNack(tag, false, true);
                        LoggerFactory.getLogger(AccountVerificationMessaging.class)
                                .warn("Account verification delivery will retry");
                    }
                }
            } finally {
                connection.close();
            }
        } catch (IOException | TimeoutException | AmqpException failure) {
            LoggerFactory.getLogger(AccountVerificationMessaging.class).warn("Account verification queue unavailable");
        }
    }

    DeliveryDisposition process(GetResponse message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.getBody());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!envelope.messageId().toString().equals(message.getProps().getMessageId())
                || !outbox.isCurrent(envelope)) {
            return DeliveryDisposition.STALE;
        }
        return delivery.deliver(envelope.eventOrTaskId());
    }

    @Scheduled(fixedDelay = 60000, scheduler = "accountVerificationScheduler")
    void cleanup() {
        store.cleanExpired(clock.instant());
    }

    @Override
    public void close() {
        consumeConnection.destroy();
        publishConnection.destroy();
    }
}
