package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes QA-owned outbox routes and consumes generation, deadline, model task and model
 * completion routes in independent containers. PostgreSQL LISTEN/NOTIFY wakes publication while
 * scheduled publish and timeout scans recover lost notifications. Delivery stays disabled until the
 * corresponding worker or model stage handler bean is provided.
 */
public final class GenerationMessaging implements AutoCloseable {
    public record Limits(int publishBatch, int consumerConcurrency, int consumerPrefetch,
            int recoveryScanLimit) {
        public Limits {
            if (publishBatch < 1 || publishBatch > 1000
                    || consumerConcurrency < 1 || consumerPrefetch < 1
                    || recoveryScanLimit < 1 || recoveryScanLimit > 1000) {
                throw new IllegalArgumentException("Generation messaging limits must be positive and bounded");
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(GenerationMessaging.class);

    private final QaGenerationTopology topology;
    private final RuntimeStateStore runtime;
    private final Limits limits;
    private final CachingConnectionFactory publishConnection;
    private final CachingConnectionFactory consumeConnection;
    private final OutboxPublishLauncher launcher;
    private final PostgresNotificationListener listener;
    private final RabbitPushConsumer pushConsumer;
    private final GenerationWorker worker;
    private final ModelStageHandler modelHandler;
    private final GenerationTimeoutScanner scanner;
    private final GenerationPayloadCodec payloadCodec = new GenerationPayloadCodec();
    private final MessageEnvelopeCodec envelopeCodec = new MessageEnvelopeCodec();
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private boolean started;
    private boolean consumersStarted;

    public GenerationMessaging(OutboxStore outbox, RuntimeStateStore runtime, QaGenerationTopology topology,
            Clock clock, CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits, DataSource dataSource, GenerationWorker worker) {
        this(outbox, runtime, topology, clock, publishConnection, consumeConnection, confirmTimeout, limits,
                dataSource, worker, null);
    }

    public GenerationMessaging(OutboxStore outbox, RuntimeStateStore runtime, QaGenerationTopology topology,
            Clock clock, CachingConnectionFactory publishConnection, CachingConnectionFactory consumeConnection,
            Duration confirmTimeout, Limits limits, DataSource dataSource, GenerationWorker worker,
            ModelStageHandler modelHandler) {
        this.runtime = Objects.requireNonNull(runtime);
        this.topology = Objects.requireNonNull(topology);
        this.limits = Objects.requireNonNull(limits);
        this.publishConnection = Objects.requireNonNull(publishConnection);
        this.consumeConnection = Objects.requireNonNull(consumeConnection);
        this.worker = worker;
        this.modelHandler = modelHandler;
        this.scanner = worker == null ? null : new GenerationTimeoutScanner(worker);
        List<OutboxRoute> routes = new ArrayList<>(topology.ownedTaskRoutes());
        routes.addAll(topology.ownedEventRoutes());
        OutboxPublisher publisher = new OutboxPublisher(Objects.requireNonNull(outbox),
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection), confirmTimeout), envelopeCodec);
        this.launcher = new OutboxPublishLauncher(outbox, publisher, runtime, Objects.requireNonNull(clock),
                routes, limits.publishBatch());
        this.listener = new PostgresNotificationListener(Objects.requireNonNull(dataSource),
                Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged),
                launcher::signalChanged);
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        startConsumer();
        launcher.start();
        listener.start();
        launcher.recoverNow();
    }

    public boolean consumerEnabled() {
        return worker != null || modelHandler != null;
    }

    public synchronized void startConsumer() {
        if ((worker == null && modelHandler == null) || consumersStarted) {
            return;
        }
        consumersStarted = true;
        try {
            for (int shard = 0; shard < topology.shardCount(); shard++) {
                if (worker != null) {
                    containers.add(pushConsumer.start(
                            topology.taskQueue(QaGenerationTopology.QA_GENERATION, shard),
                            limits.consumerConcurrency(), limits.consumerPrefetch(), this::processGeneration));
                    containers.add(pushConsumer.start(
                            topology.taskQueue(QaGenerationTopology.QA_DEADLINE, shard),
                            limits.consumerConcurrency(), limits.consumerPrefetch(), this::processDeadline));
                }
                if (modelHandler != null) {
                    for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
                        containers.add(pushConsumer.start(topology.taskQueue(route, shard),
                                limits.consumerConcurrency(), limits.consumerPrefetch(),
                                message -> processModel(route, message)));
                    }
                    containers.add(pushConsumer.start(
                            topology.taskQueue(QaGenerationTopology.MODEL_COMPLETED_QA, shard),
                            limits.consumerConcurrency(), limits.consumerPrefetch(), this::processCompleted));
                }
            }
        } catch (RuntimeException failure) {
            stopContainers();
            consumersStarted = false;
            throw failure;
        }
    }

    @Scheduled(fixedDelayString = "${QA_GENERATION_MQ_PUBLISH_SCAN_INTERVAL_MS:3000}")
    public void publishDue() {
        launcher.recoverNow();
    }

    public synchronized void publishImmediately() {
        launcher.recoverNow();
    }

    @Scheduled(fixedDelayString = "${QA_GENERATION_RECOVERY_SCAN_INTERVAL_MS:30000}")
    public void recoverDue() {
        scanTimeouts();
    }

    public int scanTimeouts() {
        return scanner == null ? 0 : scanner.scan(limits.recoveryScanLimit());
    }

    DeliveryDisposition processGeneration(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isGenerationEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        GenerationPayloads.GenerationTask task;
        try {
            task = payloadCodec.decodeTask(envelope.payloadRef());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!task.generationId().equals(envelope.sourceId())
                || task.stageRevision() != envelope.sourceVersion()
                || task.dispatchNo() != envelope.dispatchNo()) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> gate = deliveryGate(envelope);
        if (gate.isPresent()) {
            return gate.get();
        }
        if (worker == null) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            return disposition(worker.processTask(task));
        } catch (RuntimeException failure) {
            LOG.warn("Generation task delivery will retry ({})", failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    DeliveryDisposition processDeadline(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isDeadlineEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        GenerationPayloads.Deadline deadline;
        try {
            deadline = payloadCodec.decodeDeadline(envelope.payloadRef());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!deadline.generationId().equals(envelope.sourceId())) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> gate = deliveryGate(envelope);
        if (gate.isPresent()) {
            return gate.get();
        }
        if (worker == null) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            return disposition(scanner.handleDeadline(deadline));
        } catch (RuntimeException failure) {
            LOG.warn("Generation deadline delivery will retry ({})", failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    DeliveryDisposition processModel(String route, ReceivedMessage message) {
        if (route == null || !QaGenerationTopology.MODEL_TASK_ROUTES.contains(route)) {
            return DeliveryDisposition.STALE;
        }
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !commonEnvelope(envelope, route, QaGenerationTopology.MODEL_TASK_TYPE)) {
            return DeliveryDisposition.STALE;
        }
        GenerationPayloads.ModelTask task;
        try {
            task = payloadCodec.decodeModelTask(envelope.payloadRef());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!task.taskId().equals(envelope.sourceId())
                || !task.taskId().equals(envelope.eventOrTaskId())
                || task.dispatchNo() != envelope.dispatchNo()
                || task.dispatchNo() != envelope.sourceVersion()) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> gate = deliveryGate(envelope);
        if (gate.isPresent()) {
            return gate.get();
        }
        if (modelHandler == null) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            modelHandler.processModel(route, task);
            return DeliveryDisposition.PROCESSED;
        } catch (RuntimeException failure) {
            LOG.warn("Model task delivery will retry ({})", failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    DeliveryDisposition processCompleted(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null
                || !baseTaskEnvelope(envelope, QaGenerationTopology.MODEL_COMPLETED_QA,
                        QaGenerationTopology.MODEL_COMPLETED_TYPE)
                || envelope.sourceVersion() != 1 || envelope.dispatchNo() != 1) {
            return DeliveryDisposition.STALE;
        }
        GenerationPayloads.ModelCompleted completed;
        try {
            completed = payloadCodec.decodeModelCompleted(envelope.payloadRef());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!completed.businessRef().equals(envelope.sourceId())
                || !GenerationOutbox.completionId(completed.taskId()).equals(envelope.eventOrTaskId())) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> gate = deliveryGate(envelope);
        if (gate.isPresent()) {
            return gate.get();
        }
        if (modelHandler == null) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            modelHandler.processCompleted(completed);
            return DeliveryDisposition.PROCESSED;
        } catch (RuntimeException failure) {
            LOG.warn("Model completion delivery will retry ({})", failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    private Optional<DeliveryDisposition> deliveryGate(MessageEnvelope envelope) {
        Optional<AsyncRuntimeState> state = runtime.current();
        if (state.isEmpty()) {
            return Optional.of(DeliveryDisposition.DEFERRED);
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        if (state.get().gateState() != AsyncRuntimeState.GateState.OPEN) {
            return Optional.of(DeliveryDisposition.DEFERRED);
        }
        return Optional.empty();
    }

    private boolean isGenerationEnvelope(MessageEnvelope envelope) {
        return commonEnvelope(envelope, QaGenerationTopology.QA_GENERATION,
                QaGenerationTopology.QA_GENERATION_TYPE);
    }

    private boolean isDeadlineEnvelope(MessageEnvelope envelope) {
        return GenerationOutbox.deadlineId(envelope.sourceId()).equals(envelope.eventOrTaskId())
                && baseTaskEnvelope(envelope, QaGenerationTopology.QA_DEADLINE,
                QaGenerationTopology.QA_DEADLINE_TYPE)
                && envelope.sourceVersion() == 1 && envelope.dispatchNo() == 1;
    }

    private boolean commonEnvelope(MessageEnvelope envelope, String logicalRoute, String sourceType) {
        return baseTaskEnvelope(envelope, logicalRoute, sourceType)
                && envelope.eventOrTaskId().equals(envelope.sourceId());
    }

    private boolean baseTaskEnvelope(MessageEnvelope envelope, String logicalRoute, String sourceType) {
        return envelope.kind() == MessageKind.TASK
                && QaGenerationTopology.SCHEMA_VERSION.equals(envelope.schemaVersion())
                && QaGenerationTopology.PRODUCER.equals(envelope.producer())
                && sourceType.equals(envelope.sourceType())
                && QaGenerationTopology.TASK_EXCHANGE.equals(envelope.destination())
                && topology.taskRoutingKey(logicalRoute, envelope.sourceId()).equals(envelope.routingKey());
    }

    private MessageEnvelope decode(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = envelopeCodec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        return envelope.messageId().equals(message.messageId()) ? envelope : null;
    }

    private static DeliveryDisposition disposition(GenerationWorker.ProcessingOutcome outcome) {
        if (outcome == null) {
            return DeliveryDisposition.DEFERRED;
        }
        return switch (outcome) {
            case PROCESSED, RETRY_SCHEDULED, TIMED_OUT -> DeliveryDisposition.PROCESSED;
            case SKIPPED, STALE -> DeliveryDisposition.STALE;
        };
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
        listener.close();
        launcher.close();
        stopContainers();
        consumersStarted = false;
        try {
            consumeConnection.destroy();
        } finally {
            publishConnection.destroy();
        }
    }
}
