package io.github.iy88.project2.qa.attachment.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.attachment.QaAttachmentCleanup;
import io.github.iy88.project2.qa.attachment.QaAttachmentTasks;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/** Consumes committed QA attachment cleanup intents on the worker role. */
public final class QaAttachmentCleanupMessaging implements QueueSubscriptionSource, AutoCloseable {
    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
    private final QaAttachmentCleanup cleanup;
    private final Clock clock;
    private final CachingConnectionFactory consumeConnection;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer container;

    public QaAttachmentCleanupMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, QaAttachmentCleanup cleanup, Clock clock,
            CachingConnectionFactory consumeConnection) {
        this.cleanup = cleanup;
        this.clock = clock;
        this.consumeConnection = consumeConnection;
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        startConsumer();
    }

    public synchronized void startConsumer() {
        if (container != null) {
            return;
        }
        container = pushConsumer.start(QaAttachmentTasks.CLEANUP_QUEUE, 1, 1, this::process);
    }

    DeliveryDisposition process(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !QaAttachmentTasks.CLEANUP_TYPE.equals(envelope.sourceType())
                || !QaAttachmentTasks.CLEANUP_ROUTING_KEY.equals(envelope.routingKey())) {
            return DeliveryDisposition.STALE;
        }
        Target target = target(envelope.payloadRef());
        if (target == null || !envelope.sourceId().equals(target.id())) {
            return DeliveryDisposition.STALE;
        }
        return consumer.consumeCleanup(envelope, "qa.attachment.cleanup", envelope.payloadRef(), clock.instant(),
                () -> {
                    switch (target.kind()) {
                        case "attachment" -> cleanup.processAttachmentCleanup(target.id(), clock.instant());
                        case "upload" -> cleanup.processUploadCleanup(target.id(), clock.instant());
                        case "object" -> cleanup.processObjectCleanup(target.id(), clock.instant());
                        default -> throw new IllegalArgumentException("Unsupported cleanup target kind");
                    }
                    return true;
                });
    }

    private MessageEnvelope decode(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (!envelope.messageId().equals(message.messageId())) {
            return null;
        }
        return envelope;
    }

    private static Target target(String payloadRef) {
        if (payloadRef == null) {
            return null;
        }
        int separator = payloadRef.indexOf(':');
        if (separator <= 0 || separator == payloadRef.length() - 1) {
            return null;
        }
        String kind = payloadRef.substring(0, separator);
        if (!"attachment".equals(kind) && !"upload".equals(kind) && !"object".equals(kind)) {
            return null;
        }
        try {
            return new Target(kind, UUID.fromString(payloadRef.substring(separator + 1)));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer.queueSubscriptions();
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

    private record Target(String kind, UUID id) { }
}
