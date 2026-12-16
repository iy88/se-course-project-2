package io.github.iy88.project2.material.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes and consumes the material slice's owned tasks including the index write and cleanup
 * routes. Committed PostgreSQL outbox notifications arm one earliest-due timer; the scheduled
 * recovery path only covers lost notifications and broker/reconnect gaps.
 */
public final class MaterialMessaging implements AutoCloseable {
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

    private final OutboxPublishLauncher launcher;
    private final PostgresNotificationListener listener;
    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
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
            Duration confirmTimeout, Limits limits, DataSource dataSource) {
        this.limits = limits;
        this.extractions = extractions;
        this.cleanups = cleanups;
        this.clock = clock;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        OutboxPublisher publisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), confirmTimeout), codec);
        this.launcher = new OutboxPublishLauncher(outbox, publisher, runtime, clock,
                MaterialTasks.PUBLISHED_ROUTES, limits.publishBatch());
        this.listener = dataSource == null ? null : new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged),
                launcher::signalChanged);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    public MaterialMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialExtractions extractions, MaterialCleanups cleanups, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits) {
        this(outbox, runtime, receipts, transactions, extractions, cleanups, clock, publishConnection,
                consumeConnection, confirmTimeout, limits, null);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        startConsumer();
        launcher.start();
        if (listener != null) {
            listener.start();
        }
        launcher.recoverNow();
    }

    @Scheduled(fixedDelayString = "${MATERIAL_OUTBOX_PUBLISH_SCAN_INTERVAL_MS:3000}")
    public void publishDue() {
        launcher.recoverNow();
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
        if (listener != null) {
            listener.close();
        }
        launcher.close();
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
