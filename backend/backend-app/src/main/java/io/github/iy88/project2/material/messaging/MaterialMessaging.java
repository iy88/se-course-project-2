package io.github.iy88.project2.material.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes and consumes the material slice's own extraction and cleanup tasks. The outbox row is
 * written in the same transaction as the business change; the scheduled publisher is the recovery
 * path when a PostgreSQL notification or the broker was unavailable.
 */
public final class MaterialMessaging implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialMessaging.class);
    private final Limits limits;

    record Limits(int publishBatch, int extractionConcurrency, int extractionPrefetch,
            int cleanupConcurrency, int cleanupPrefetch) {
        Limits {
            if (publishBatch < 1 || extractionConcurrency < 1 || extractionPrefetch < 1
                    || cleanupConcurrency < 1 || cleanupPrefetch < 1) {
                throw new IllegalArgumentException("Material messaging limits must be positive.");
            }
        }
    }

    private final OutboxPublisher publisher;
    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
    private final RuntimeStateStore runtime;
    private final MaterialExtractions extractions;
    private final MaterialCleanups cleanups;
    private final Clock clock;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer extractionContainer;
    private SimpleMessageListenerContainer cleanupContainer;

    public MaterialMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialExtractions extractions, MaterialCleanups cleanups, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits) {
        this.limits = limits;
        this.runtime = runtime;
        this.extractions = extractions;
        this.cleanups = cleanups;
        this.clock = clock;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        this.publisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), confirmTimeout), codec);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        startConsumer();
        publishDue();
    }

    @Scheduled(fixedDelayString = "${MATERIAL_OUTBOX_PUBLISH_SCAN_INTERVAL_MS:3000}")
    public synchronized void publishDue() {
        AsyncRuntimeState state = runtime.current().orElse(null);
        if (state == null || state.gateState() != AsyncRuntimeState.GateState.OPEN) {
            return;
        }
        try {
            publisher.publishDue(state.recoveryEpoch(), MaterialTasks.EXTRACT_ROUTE, limits.publishBatch(),
                    clock.instant());
            publisher.publishDue(state.recoveryEpoch(), MaterialTasks.CLEANUP_ROUTE, limits.publishBatch(),
                    clock.instant());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            LOG.warn("Material outbox publishing will retry ({})", failure.getClass().getSimpleName());
        }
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
        return consumer.consumeOnce(envelope, "material.extraction", Integer.toString(attempt), clock.instant(),
                () -> extractions.run(envelope.sourceId(), attempt, clock.instant()));
    }

    DeliveryDisposition processCleanup(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !MaterialTasks.CLEANUP_TYPE.equals(envelope.sourceType())
                || !MaterialTasks.CLEANUP_ROUTING_KEY.equals(envelope.routingKey())
                || !envelope.payloadRef().startsWith(envelope.sourceId() + ":")) {
            return DeliveryDisposition.STALE;
        }
        return consumer.consumeOnce(envelope, "material.cleanup", "root", clock.instant(),
                () -> deleteObject(envelope.sourceId()));
    }

    private void deleteObject(UUID objectId) {
        Optional<MaterialObjectEntity> object = cleanups.find(objectId)
                .filter(candidate -> "CLEANUP_PENDING".equals(candidate.objectStatus()));
        if (object.isEmpty()) {
            return;
        }
        try {
            cleanups.delete(object.get());
        } catch (IOException failure) {
            throw new IllegalStateException("Material object cleanup will retry", failure);
        }
        cleanups.markDeleted(objectId);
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
        try {
            consumeConnection.destroy();
        } finally {
            publishConnection.destroy();
        }
    }
}
