package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.kernel.AccountIdentityChangeService;
import io.github.iy88.project2.account.kernel.AccountIdentityChangeService.IdentityChangeView;
import io.github.iy88.project2.account.kernel.IdentityChangeContract;
import io.github.iy88.project2.account.kernel.IdentityChangeContract.Consumer;
import io.github.iy88.project2.account.kernel.IdentityChangeDeliveryEntity.DeliveryExecutionContext;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes the two identity.changed routes and runs independent course/feedback consumers.
 * Each object and the root confirmation commit in their own PostgreSQL transactions.
 */
public final class IdentityChangeMessaging implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(IdentityChangeMessaging.class);

    public record Limits(int publishBatch, int courseConcurrency, int coursePrefetch,
            int feedbackConcurrency, int feedbackPrefetch) {
        public Limits {
            if (publishBatch < 1 || publishBatch > 1000 || courseConcurrency < 1 || coursePrefetch < 1
                    || feedbackConcurrency < 1 || feedbackPrefetch < 1) {
                throw new IllegalArgumentException("Identity change messaging limits must be valid.");
            }
        }

        public static Limits defaults() {
            return new Limits(20, 1, 1, 1, 1);
        }
    }

    private final ConsumerReceiptStore receipts;
    private final TransactionRunner transactions;
    private final AccountIdentityChangeService changes;
    private final CourseMaintenanceService courseMaintenance;
    private final FeedbackHandling feedbackHandling;
    private final Clock clock;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final OutboxPublishLauncher launcher;
    private final PostgresNotificationListener listener;
    private final RabbitPushConsumer pushConsumer;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private SimpleMessageListenerContainer courseContainer;
    private SimpleMessageListenerContainer feedbackContainer;

    public IdentityChangeMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, AccountIdentityChangeService changes,
            CourseMaintenanceService courseMaintenance, FeedbackHandling feedbackHandling, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits) {
        this(outbox, runtime, receipts, transactions, changes, courseMaintenance, feedbackHandling, clock,
                publishConnection, consumeConnection, confirmTimeout, limits, null);
    }

    public IdentityChangeMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, AccountIdentityChangeService changes,
            CourseMaintenanceService courseMaintenance, FeedbackHandling feedbackHandling, Clock clock,
            CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits, DataSource dataSource) {
        this.receipts = receipts;
        this.transactions = transactions;
        this.changes = changes;
        this.runtime = runtime;
        this.courseMaintenance = courseMaintenance;
        this.feedbackHandling = feedbackHandling;
        this.clock = clock;
        this.publishConnection = publishConnection;
        this.consumeConnection = consumeConnection;
        OutboxPublisher publisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), confirmTimeout), codec);
        this.launcher = new OutboxPublishLauncher(outbox, publisher, runtime, clock,
                IdentityChangeContract.ROUTES, limits.publishBatch());
        this.listener = dataSource == null ? null : new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged),
                launcher::signalChanged);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
        this.limits = limits;
    }

    private final Limits limits;

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        startConsumers();
        launcher.start();
        if (listener != null) {
            listener.start();
        }
        launcher.recoverNow();
    }

    @Scheduled(fixedDelayString = "${IDENTITY_CHANGE_MQ_PUBLISH_SCAN_INTERVAL_MS:3000}")
    public void publishDue() {
        launcher.recoverNow();
    }

    public void publishImmediately() {
        launcher.recoverNow();
    }

    public synchronized void startConsumer() {
        startConsumers();
    }

    public synchronized void startConsumers() {
        if (courseContainer != null) {
            return;
        }
        courseContainer = pushConsumer.start(IdentityChangeContract.COURSE_QUEUE, limits.courseConcurrency(),
                limits.coursePrefetch(), this::processCourse);
        feedbackContainer = pushConsumer.start(IdentityChangeContract.FEEDBACK_QUEUE,
                limits.feedbackConcurrency(), limits.feedbackPrefetch(), this::processFeedback);
    }

    public DeliveryDisposition processCourse(ReceivedMessage message) {
        return process(message, Consumer.COURSE);
    }

    public DeliveryDisposition processFeedback(ReceivedMessage message) {
        return process(message, Consumer.FEEDBACK);
    }

    private DeliveryDisposition process(ReceivedMessage message, Consumer consumer) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !validEnvelope(envelope, consumer)) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> fence = deliveryFence(envelope);
        if (fence.isPresent()) {
            return fence.get();
        }
        BeginOutcome begun;
        try {
            begun = begin(envelope, consumer);
        } catch (RuntimeException failure) {
            LOG.warn("Identity change {} begin will retry", consumer.destination());
            return DeliveryDisposition.DEFERRED;
        }
        if (begun.disposition() != null) {
            return begun.disposition();
        }
        try {
            processObjects(begun.view(), consumer);
            return completeRoot(begun.view(), consumer, begun.context());
        } catch (StaleIdentityExecutionException stale) {
            return DeliveryDisposition.STALE;
        } catch (RuntimeException failure) {
            recordFailure(begun.view(), consumer, begun.context(), failure);
            LOG.warn("Identity change {} processing will retry", consumer.destination(), failure);
            return DeliveryDisposition.DEFERRED;
        }
    }

    private BeginOutcome begin(MessageEnvelope envelope, Consumer consumer) {
        try {
            return transactions.inTransaction(() -> {
                UUID changeId = envelope.eventOrTaskId();
                Optional<DeliveryExecutionContext> context = changes.beginIdentityChange(changeId,
                        consumer.code(), envelope.dispatchNo(), clock.instant());
                if (context.isEmpty()) {
                    try {
                        IdentityChangeView view = changes.readIdentityChange(changeId, consumer.code());
                        return new BeginOutcome("COMPLETED".equals(view.deliveryStatus())
                                ? DeliveryDisposition.DUPLICATE : DeliveryDisposition.STALE, null, null);
                    } catch (IllegalArgumentException missing) {
                        return new BeginOutcome(DeliveryDisposition.STALE, null, null);
                    }
                }
                IdentityChangeView view = changes.readIdentityChange(changeId, consumer.code());
                if (!view.accountId().equals(envelope.sourceId())) {
                    throw new StaleIdentityExecutionException();
                }
                return new BeginOutcome(null, view, context.get());
            });
        } catch (StaleIdentityExecutionException stale) {
            return new BeginOutcome(DeliveryDisposition.STALE, null, null);
        }
    }

    private void processObjects(IdentityChangeView view, Consumer consumer) {
        List<UUID> objectIds = consumer == Consumer.COURSE
                ? courseMaintenance.identityChangeCourseIds(view.accountId())
                : feedbackHandling.identityChangeFeedbackIds(view.accountId());
        List<UUID> ordered = new ArrayList<>(objectIds == null ? List.of() : objectIds);
        ordered.sort(UUID::compareTo);
        RuntimeException firstFailure = null;
        for (UUID objectId : ordered) {
            try {
                processObject(view, consumer, objectId);
            } catch (RuntimeException failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                } else {
                    firstFailure.addSuppressed(failure);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    private void processObject(IdentityChangeView view, Consumer consumer, UUID objectId) {
        transactions.inTransaction(() -> {
            ConsumerReceiptKey key = new ConsumerReceiptKey(view.changeId(), consumer.receiptConsumer(),
                    objectId.toString());
            if (!receipts.claim(key, clock.instant().truncatedTo(ChronoUnit.MICROS))) {
                return false;
            }
            if (consumer == Consumer.COURSE) {
                courseMaintenance.reevaluateIdentityChangeCourse(objectId, view.accountId(), view.changeType(),
                        view.occurredAt());
            } else {
                feedbackHandling.reevaluateIdentityChangeFeedback(objectId, view.accountId(), view.occurredAt());
            }
            receipts.complete(key);
            return true;
        });
    }

    private DeliveryDisposition completeRoot(IdentityChangeView view, Consumer consumer,
            DeliveryExecutionContext context) {
        try {
            return transactions.inTransaction(() -> {
                ConsumerReceiptKey root = new ConsumerReceiptKey(view.changeId(), consumer.receiptConsumer(),
                        IdentityChangeContract.ROOT_SCOPE);
                var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
                if (!receipts.claim(root, now)) {
                    return DeliveryDisposition.DUPLICATE;
                }
                if (!changes.completeIdentityChange(view.changeId(), consumer.code(), context, now)) {
                    throw new StaleIdentityExecutionException();
                }
                receipts.complete(root);
                return DeliveryDisposition.PROCESSED;
            });
        } catch (StaleIdentityExecutionException stale) {
            throw stale;
        }
    }

    private void recordFailure(IdentityChangeView view, Consumer consumer, DeliveryExecutionContext context,
            RuntimeException failure) {
        try {
            transactions.inTransaction(() -> changes.recordIdentityFailure(view.changeId(), consumer.code(),
                    context, errorCode(failure)));
        } catch (RuntimeException bookkeepingFailure) {
            LOG.warn("Identity change {} failure bookkeeping will retry", consumer.destination());
        }
    }

    private static String errorCode(Throwable failure) {
        for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
            if (cursor instanceof FeedbackFailure feedback && feedback.code() != null) {
                return feedback.code();
            }
            if (cursor instanceof CourseFailure course && course.code() != null) {
                return course.code();
            }
        }
        return "IDENTITY_CHANGE_DELIVERY_FAILED";
    }

    private Optional<DeliveryDisposition> deliveryFence(MessageEnvelope envelope) {
        var state = runtimeState();
        if (state.isEmpty()) {
            return Optional.of(DeliveryDisposition.DEFERRED);
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        return state.get().gateState() == AsyncRuntimeState.GateState.OPEN
                ? Optional.empty() : Optional.of(DeliveryDisposition.DEFERRED);
    }

    private Optional<AsyncRuntimeState> runtimeState() {
        return runtime.current();
    }

    private final RuntimeStateStore runtime;

    private MessageEnvelope decode(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return envelope.messageId().equals(message.messageId()) ? envelope : null;
    }

    private static boolean validEnvelope(MessageEnvelope envelope, Consumer consumer) {
        return envelope.kind() == MessageKind.EVENT
                && IdentityChangeContract.SCHEMA_VERSION.equals(envelope.schemaVersion())
                && IdentityChangeContract.PRODUCER.equals(envelope.producer())
                && IdentityChangeContract.SOURCE_TYPE.equals(envelope.sourceType())
                && consumer.destination().equals(envelope.destination())
                && consumer.routingKey().equals(envelope.routingKey())
                && envelope.payloadRef().equals(IdentityChangeContract.payloadRef(envelope.eventOrTaskId()))
                && envelope.dispatchNo() >= IdentityChangeContract.INITIAL_DISPATCH;
    }

    @Override
    public synchronized void close() {
        if (listener != null) {
            listener.close();
        }
        launcher.close();
        if (courseContainer != null) {
            courseContainer.stop();
            courseContainer.destroy();
            courseContainer = null;
        }
        if (feedbackContainer != null) {
            feedbackContainer.stop();
            feedbackContainer.destroy();
            feedbackContainer = null;
        }
        try {
            consumeConnection.destroy();
        } finally {
            publishConnection.destroy();
        }
    }

    private record BeginOutcome(DeliveryDisposition disposition, IdentityChangeView view,
            DeliveryExecutionContext context) { }

    private static final class StaleIdentityExecutionException extends RuntimeException { }
}
