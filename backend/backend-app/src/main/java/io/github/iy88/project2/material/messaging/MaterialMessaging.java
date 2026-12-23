package io.github.iy88.project2.material.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * Consumes committed material extract and cleanup tasks on the worker role.
 */
public final class MaterialMessaging implements QueueSubscriptionSource, AutoCloseable {
    private final Limits limits;

    record Limits(int extractionConcurrency, int extractionPrefetch,
            int cleanupConcurrency, int cleanupPrefetch) {
        Limits {
            if (extractionConcurrency < 1 || extractionPrefetch < 1
                    || cleanupConcurrency < 1 || cleanupPrefetch < 1) {
                throw new IllegalArgumentException("Material messaging limits must be positive.");
            }
        }
    }

    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
    private final MaterialExtractions extractions;
    private final MaterialCleanups cleanups;
    private final Clock clock;
    private final CachingConnectionFactory consumeConnection;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer extractionContainer;
    private SimpleMessageListenerContainer cleanupContainer;

    public MaterialMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialExtractions extractions, MaterialCleanups cleanups, Clock clock,
            CachingConnectionFactory consumeConnection, Limits limits) {
        this.limits = limits;
        this.extractions = extractions;
        this.cleanups = cleanups;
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
        if (extractionContainer != null) {
            return;
        }
        extractionContainer = pushConsumer.start(MaterialTasks.EXTRACT_QUEUE, limits.extractionConcurrency(),
                limits.extractionPrefetch(), this::processExtraction);
        cleanupContainer = pushConsumer.start(MaterialTasks.CLEANUP_QUEUE, limits.cleanupConcurrency(),
                limits.cleanupPrefetch(), this::processCleanup);
    }

    DeliveryDisposition processExtraction(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !MaterialTasks.EXTRACTION_TYPE.equals(envelope.sourceType())
                || !MaterialTasks.EXTRACT_ROUTING_KEY.equals(envelope.routingKey())) {
            return DeliveryDisposition.STALE;
        }
        int attempt = attemptOf(envelope);
        if (attempt < 0) {
            return DeliveryDisposition.STALE;
        }
        return consumer.consumeDurable(envelope, "material.extraction", Integer.toString(attempt), clock.instant(),
                () -> {
                    extractions.run(envelope.sourceId(), attempt, clock.instant());
                    return true;
                });
    }

    DeliveryDisposition processCleanup(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !MaterialTasks.CLEANUP_TYPE.equals(envelope.sourceType())
                || !MaterialTasks.CLEANUP_ROUTING_KEY.equals(envelope.routingKey())
                || !envelope.payloadRef().startsWith(envelope.sourceId() + ":")) {
            return DeliveryDisposition.STALE;
        }
        return consumer.consumeCleanup(envelope, "material.cleanup", Integer.toString(envelope.dispatchNo()),
                clock.instant(), () -> cleanObject(envelope));
    }

    private boolean cleanObject(MessageEnvelope envelope) {
        String objectKey = envelope.payloadRef().substring(envelope.sourceId().toString().length() + 1);
        var deletion = cleanups.claim(envelope.sourceId(), objectKey, clock.instant());
        if (deletion.isPresent()) {
            if (deletion.get().waitingForWriter()) {
                return false;
            }
            deleteObject(deletion.get());
        }
        return true;
    }

    private void deleteObject(MaterialCleanups.Deletion deletion) {
        try {
            cleanups.delete(deletion);
        } catch (IOException failure) {
            throw new IllegalStateException("Material object cleanup will retry", failure);
        }
        cleanups.markDeleted(deletion, clock.instant());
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

    private static int attemptOf(MessageEnvelope envelope) {
        String ref = envelope.payloadRef();
        int separator = ref.lastIndexOf(':');
        if (separator <= 0 || !ref.substring(0, separator).equals(envelope.sourceId().toString())) {
            return -1;
        }
        try {
            int attempt = Integer.parseInt(ref.substring(separator + 1));
            return attempt >= 0 ? attempt : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer.queueSubscriptions();
    }

    @Override
    public synchronized void close() {
        if (extractionContainer != null) {
            extractionContainer.stop();
            extractionContainer.destroy();
            extractionContainer = null;
        }
        if (cleanupContainer != null) {
            cleanupContainer.stop();
            cleanupContainer.destroy();
            cleanupContainer = null;
        }
        consumeConnection.destroy();
    }
}
