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
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * Worker consumer for question-accepted activity references. Each shard subscribes to the
 * matching route, the receipt and the student projection share one commit, and the fact is
 * loaded from the QA reader instead of the message payload.
 */
public final class QuestionActivityMessaging implements QueueSubscriptionSource, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(QuestionActivityMessaging.class);
    public static final String EXCHANGE = "project2.event";
    public static final String ROUTE = "qa.question-accepted.statistics";
    public static final String CONSUMER_NAME = ROUTE;
    public static final String SCOPE_KEY = "student-questions";
    private static final String SOURCE_TYPE = "qa.question-activity";
    private static final String SCHEMA_VERSION = "1";
    private static final String PRODUCER = "qa";

    public record Limits(int consumerConcurrency, int consumerPrefetch) {
        public Limits {
            if (consumerConcurrency < 1 || consumerPrefetch < 1) {
                throw new IllegalArgumentException("Question activity messaging limits must be positive.");
            }
        }
    }

    private final RuntimeStateStore runtime;
    private final IdempotentConsumer consumer;
    private final QuestionActivityPort facts;
    private final QuestionActivityProjector projector;
    private final Clock clock;
    private final RabbitPushConsumer pushConsumer;
    private final CachingConnectionFactory connection;
    private final int shardCount;
    private final Limits limits;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private boolean started;

    public QuestionActivityMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, QuestionActivityPort facts, QuestionActivityProjector projector,
            Clock clock, CachingConnectionFactory connection, int shardCount, Limits limits) {
        this(runtime, receipts, transactions, facts, projector, clock, connection,
                new RabbitPushConsumer(Objects.requireNonNull(connection, "connection")), shardCount, limits);
    }

    QuestionActivityMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, QuestionActivityPort facts, QuestionActivityProjector projector,
            Clock clock, CachingConnectionFactory connection, RabbitPushConsumer pushConsumer, int shardCount,
            Limits limits) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        this.facts = facts;
        this.projector = Objects.requireNonNull(projector, "projector");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.connection = Objects.requireNonNull(connection, "connection");
        this.pushConsumer = Objects.requireNonNull(pushConsumer, "pushConsumer");
        if (shardCount < 1 || shardCount > 256) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be between 1 and 256");
        }
        this.shardCount = shardCount;
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public static String routingKey(int shard) {
        if (shard < 0 || shard > 255) {
            throw new IllegalArgumentException("Question activity shard must be between 0 and 255");
        }
        return ROUTE + "." + shard;
    }

    public static String queueName(int shard) {
        return EXCHANGE + "." + routingKey(shard);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (facts == null) {
            LOG.debug("Question activity consumer stays idle until the question activity reader is installed");
            return;
        }
        if (started) {
            return;
        }
        try {
            for (int shard = 0; shard < shardCount; shard++) {
                int shardIndex = shard;
                containers.add(pushConsumer.start(queueName(shardIndex), limits.consumerConcurrency(),
                        limits.consumerPrefetch(), message -> process(message, shardIndex)));
            }
            started = true;
        } catch (RuntimeException failure) {
            stopContainers();
            throw failure;
        }
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer.queueSubscriptions();
    }

    DeliveryDisposition process(ReceivedMessage message, int shard) {
        if (shard < 0 || shard >= shardCount) {
            return DeliveryDisposition.STALE;
        }
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isQuestionActivity(envelope, shard)) {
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
        try {
            return consumer.consumeOnce(envelope, CONSUMER_NAME, SCOPE_KEY, clock.instant(),
                    () -> project(envelope));
        } catch (RuntimeException failure) {
            LOG.warn("Question activity {} will retry ({})", envelope.eventOrTaskId(),
                    failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    int shardCount() {
        return shardCount;
    }

    Limits limits() {
        return limits;
    }

    private void project(MessageEnvelope envelope) {
        if (facts == null) {
            throw new IllegalStateException("Question activity reader is not installed");
        }
        var fact = facts.read(envelope.eventOrTaskId());
        if (fact == null || !envelope.eventOrTaskId().equals(fact.eventId())
                || !envelope.sourceId().equals(fact.sessionId())) {
            throw new IllegalStateException("Question activity did not match the published reference");
        }
        projector.consume(fact);
    }

    private MessageEnvelope decode(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (envelope == null || !envelope.messageId().equals(message.messageId())) {
            return null;
        }
        return envelope;
    }

    private static boolean isQuestionActivity(MessageEnvelope envelope, int shard) {
        return envelope.kind() == MessageKind.EVENT
                && SCHEMA_VERSION.equals(envelope.schemaVersion())
                && PRODUCER.equals(envelope.producer())
                && SOURCE_TYPE.equals(envelope.sourceType())
                && envelope.sourceVersion() == 1
                && EXCHANGE.equals(envelope.destination())
                && routingKey(shard).equals(envelope.routingKey())
                && envelope.eventOrTaskId().toString().equals(envelope.payloadRef());
    }

    private void stopContainers() {
        for (SimpleMessageListenerContainer container : containers) {
            container.stop();
            container.destroy();
        }
        containers.clear();
    }

    @Override
    public synchronized void close() {
        try {
            stopContainers();
        } finally {
            connection.destroy();
        }
    }
}
