package io.github.iy88.project2.notification.runtime;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationRoutes;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Consumes the notification.inbox task on the worker role. The recipient business key and durable
 * dispatch round make redelivery idempotent.
 */
public final class NotificationMessaging implements QueueSubscriptionSource, AutoCloseable {
    public record Limits(int consumerConcurrency, int consumerPrefetch) {
        public Limits {
            if (consumerConcurrency < 1 || consumerPrefetch < 1) {
                throw new IllegalArgumentException("Notification messaging limits must be positive.");
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(NotificationMessaging.class);
    public static final OutboxRoute INBOX_ROUTE = new OutboxRoute(
            NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY);

    private final Limits limits;
    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
    private final NotificationInboxService inbox;
    private final TransactionRunner transactions;
    private final Clock clock;
    private final CachingConnectionFactory consumeConnection;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer container;

    public NotificationMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, NotificationInboxService inbox, Clock clock,
            CachingConnectionFactory consumeConnection, Limits limits) {
        this.limits = Objects.requireNonNull(limits);
        this.inbox = Objects.requireNonNull(inbox);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.consumeConnection = Objects.requireNonNull(consumeConnection);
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
        container = pushConsumer.start(NotificationRoutes.INBOX_QUEUE, limits.consumerConcurrency(),
                limits.consumerPrefetch(), this::process);
    }

    DeliveryDisposition process(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isInboxEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        try {
            return consumer.consumeOnce(envelope, NotificationInboxService.CONSUMER_NAME,
                    NotificationInboxService.SCOPE_KEY, clock.instant(),
                    () -> inbox.deliver(envelope.eventOrTaskId(), envelope.dispatchNo()));
        } catch (NotificationInboxService.IntentNotFoundException | NotificationInboxService.StaleDispatchException
                | NotificationInboxService.FailedIntentException stale) {
            return DeliveryDisposition.STALE;
        } catch (RuntimeException failure) {
            return recordFailure(envelope, failure);
        }
    }

    private DeliveryDisposition recordFailure(MessageEnvelope envelope, RuntimeException failure) {
        String errorCode = errorCode(failure);
        try {
            boolean recorded = Boolean.TRUE.equals(transactions.inTransaction(() ->
                    inbox.recordFailure(envelope.eventOrTaskId(), envelope.dispatchNo(), errorCode,
                            envelope.messageId())));
            if (recorded) {
                LOG.warn("Notification intent {} failed delivery ({})", envelope.eventOrTaskId(), errorCode);
            }
            // The next durable dispatch round is now committed, so the current delivery is acknowledged.
            return DeliveryDisposition.PROCESSED;
        } catch (RuntimeException bookkeepingFailure) {
            LOG.warn("Notification intent {} retry bookkeeping will retry", envelope.eventOrTaskId());
            return DeliveryDisposition.DEFERRED;
        }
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

    private static boolean isInboxEnvelope(MessageEnvelope envelope) {
        return envelope.kind() == MessageKind.TASK
                && NotificationRoutes.SCHEMA_VERSION.equals(envelope.schemaVersion())
                && NotificationRoutes.PRODUCER.equals(envelope.producer())
                && NotificationRoutes.SOURCE_TYPE.equals(envelope.sourceType())
                && NotificationRoutes.EXCHANGE.equals(envelope.destination())
                && NotificationRoutes.INBOX_ROUTING_KEY.equals(envelope.routingKey())
                && envelope.sourceVersion() == 1
                && envelope.eventOrTaskId().equals(envelope.sourceId())
                && envelope.eventOrTaskId().toString().equals(envelope.payloadRef());
    }

    static String errorCode(Throwable failure) {
        Throwable cursor = failure;
        for (int depth = 0; cursor != null && depth < 8; depth++, cursor = cursor.getCause()) {
            if (cursor instanceof DataIntegrityViolationException) {
                return "NOTIFICATION_DATA_INTEGRITY";
            }
            if (cursor instanceof DataAccessException) {
                return "NOTIFICATION_DB_UNAVAILABLE";
            }
        }
        return "NOTIFICATION_DELIVERY_FAILED";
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
}
