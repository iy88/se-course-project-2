package io.github.iy88.project2.statistics.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.access.MaterialOpenProjectionOutbox;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.statistics.MaterialOpenProjectionWorker;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * Worker consumer for material-open tasks. The receipt commits with the projection of the
 * delivered fact. The separate feed scan advances the durable checkpoint.
 */
public final class StatisticsMessaging implements QueueSubscriptionSource, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(StatisticsMessaging.class);
    public static final String QUEUE = MaterialOpenProjectionOutbox.QUEUE;
    public static final String CONSUMER_NAME = MaterialOpenProjectionOutbox.CONSUMER_NAME;
    public static final String SCOPE_KEY = MaterialOpenProjectionOutbox.SCOPE_KEY;

    public record Limits(int consumerConcurrency, int consumerPrefetch) {
        public Limits {
            if (consumerConcurrency < 1 || consumerPrefetch < 1) {
                throw new IllegalArgumentException("Statistics messaging limits must be positive.");
            }
        }
    }

    private final RuntimeStateStore runtime;
    private final IdempotentConsumer consumer;
    private final MaterialOpenProjectionWorker projection;
    private final Clock clock;
    private final RabbitPushConsumer pushConsumer;
    private final CachingConnectionFactory connection;
    private final Limits limits;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer container;

    public StatisticsMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialOpenProjectionWorker projection, Clock clock,
            CachingConnectionFactory connection, Limits limits) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        this.projection = Objects.requireNonNull(projection, "projection");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.pushConsumer = new RabbitPushConsumer(Objects.requireNonNull(connection, "connection"));
        this.connection = connection;
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (container != null) {
            return;
        }
        container = pushConsumer.start(QUEUE, limits.consumerConcurrency(), limits.consumerPrefetch(),
                this::process);
    }

    DeliveryDisposition process(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isMaterialOpenTask(envelope)) {
            return DeliveryDisposition.STALE;
        }
        var state = runtime.current();
        if (state.isEmpty()) {
            return DeliveryDisposition.DEFERRED;
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return DeliveryDisposition.STALE;
        }
        if (state.get().gateState() != AsyncRuntimeState.GateState.OPEN) {
            return DeliveryDisposition.DEFERRED;
        }
        DeliveryDisposition disposition;
        try {
            disposition = consumer.consumeOnce(envelope, CONSUMER_NAME, SCOPE_KEY,
                    clock.instant(), () -> projection.projectNow(envelope.eventOrTaskId()));
        } catch (RuntimeException failure) {
            LOG.warn("Material open statistics task {} will retry ({})", envelope.eventOrTaskId(),
                    failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
        if (disposition == DeliveryDisposition.PROCESSED || disposition == DeliveryDisposition.DUPLICATE) {
            wakeProjection();
        }
        return disposition;
    }

    private void wakeProjection() {
        try {
            // The receipt and projection already committed; a lost wake only delays the feed scan.
            projection.wake();
        } catch (RuntimeException failure) {
            LOG.warn("Material open projection wake failed ({})", failure.getClass().getSimpleName());
        }
    }

    Limits limits() {
        return limits;
    }

    private MessageEnvelope decode(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return envelope.messageId().equals(message.messageId()) ? envelope : null;
    }

    private static boolean isMaterialOpenTask(MessageEnvelope envelope) {
        return envelope.kind() == MessageKind.TASK
                && MaterialOpenProjectionOutbox.SCHEMA_VERSION.equals(envelope.schemaVersion())
                && MaterialOpenProjectionOutbox.PRODUCER.equals(envelope.producer())
                && MaterialOpenProjectionOutbox.SOURCE_TYPE.equals(envelope.sourceType())
                && MaterialOpenProjectionOutbox.EXCHANGE.equals(envelope.destination())
                && MaterialOpenProjectionOutbox.ROUTING_KEY.equals(envelope.routingKey())
                && envelope.sourceVersion() == 1
                && envelope.sourceId().equals(envelope.eventOrTaskId())
                && envelope.payloadRef().equals(envelope.eventOrTaskId().toString());
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer.queueSubscriptions();
    }

    @Override
    public synchronized void close() {
        try {
            if (container != null) {
                container.stop();
                container.destroy();
                container = null;
            }
        } finally {
            connection.destroy();
        }
    }
}
