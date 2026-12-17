package io.github.iy88.project2.notification.runtime;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.notification.NotificationInboxService;
import io.github.iy88.project2.notification.NotificationRoutes;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes and consumes the notification.inbox task. A committed PostgreSQL outbox notification
 * immediately coalesces a wake-up; the scan is recovery for lost wake-ups and delayed retries.
 */
public final class NotificationMessaging implements AutoCloseable {
    public record Limits(int publishBatch, int consumerConcurrency, int consumerPrefetch) {
        public Limits {
            if (publishBatch < 1 || publishBatch > 1000 || consumerConcurrency < 1 || consumerPrefetch < 1) {
                throw new IllegalArgumentException("Notification messaging limits must be positive.");
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(NotificationMessaging.class);
    public static final OutboxRoute INBOX_ROUTE = new OutboxRoute(
            NotificationRoutes.EXCHANGE, NotificationRoutes.INBOX_ROUTING_KEY);

    private final Limits limits;
    private final OutboxPublishLauncher launcher;
    private final PostgresNotificationListener listener;
    private final RabbitPushConsumer pushConsumer;
    private final IdempotentConsumer consumer;
    private final NotificationInboxService inbox;
    private final TransactionRunner transactions;
    private final Clock clock;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer container;

    public NotificationMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, NotificationInboxService inbox, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits, DataSource dataSource) {
        this.limits = Objects.requireNonNull(limits);
        this.inbox = Objects.requireNonNull(inbox);
        this.transactions = Objects.requireNonNull(transactions);
        this.clock = Objects.requireNonNull(clock);
        this.publishConnection = Objects.requireNonNull(publishConnection);
        this.consumeConnection = Objects.requireNonNull(consumeConnection);
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        OutboxPublisher publisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), confirmTimeout), codec);
        this.launcher = new OutboxPublishLauncher(outbox, publisher, runtime, clock, List.of(INBOX_ROUTE),
                limits.publishBatch());
        this.listener = dataSource == null ? null : new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged), launcher::signalChanged);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    public NotificationMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, NotificationInboxService inbox, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits) {
        this(outbox, runtime, receipts, transactions, inbox, clock, publishConnection, consumeConnection,
                confirmTimeout, limits, null);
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

    @Scheduled(fixedDelayString = "${NOTIFICATION_MQ_PUBLISH_SCAN_INTERVAL_MS:3000}")
    public void publishDue() {
        launcher.recoverNow();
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
    public synchronized void close() {
        if (listener != null) {
            listener.close();
        }
        launcher.close();
        if (container != null) {
            container.stop();
            container.destroy();
            container = null;
        }
        try {
            consumeConnection.destroy();
        } finally {
            publishConnection.destroy();
        }
    }
}
