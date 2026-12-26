package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * Consumes committed QA generation, deadline, title, model task and completion routes on the worker role.
 * Publication and delivery recovery belong to the single scheduler outbox publisher.
 */
public final class GenerationMessaging implements QueueSubscriptionSource, AutoCloseable {
    public record Limits(int consumerConcurrency, int consumerPrefetch, int generateConcurrency) {
        public Limits(int consumerConcurrency, int consumerPrefetch) {
            this(consumerConcurrency, consumerPrefetch, consumerConcurrency);
        }

        public Limits {
            if (consumerConcurrency < 1 || consumerPrefetch < 1 || generateConcurrency < 1) {
                throw new IllegalArgumentException("Generation messaging limits must be positive");
            }
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(GenerationMessaging.class);

    private final QaGenerationTopology topology;
    private final RuntimeStateStore runtime;
    private final Limits limits;
    private final CachingConnectionFactory consumeConnection;
    private final RabbitPushConsumer pushConsumer;
    private final GenerationWorker worker;
    private final ModelStageHandler modelHandler;
    private final QaTitleWorker titleWorker;
    private final GenerationPayloadCodec payloadCodec = new GenerationPayloadCodec();
    private final MessageEnvelopeCodec envelopeCodec = new MessageEnvelopeCodec();
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private boolean started;
    private boolean consumersStarted;

    public GenerationMessaging(RuntimeStateStore runtime, QaGenerationTopology topology,
            CachingConnectionFactory consumeConnection, Limits limits, GenerationWorker worker,
            ModelStageHandler modelHandler, QaTitleWorker titleWorker) {
        this.runtime = Objects.requireNonNull(runtime);
        this.topology = Objects.requireNonNull(topology);
        this.consumeConnection = Objects.requireNonNull(consumeConnection);
        this.limits = Objects.requireNonNull(limits);
        this.worker = worker;
        this.modelHandler = modelHandler;
        this.titleWorker = titleWorker;
        this.pushConsumer = new RabbitPushConsumer(consumeConnection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        startConsumer();
    }

    public boolean consumerEnabled() {
        return worker != null || modelHandler != null || titleWorker != null;
    }

    public synchronized void startConsumer() {
        if (!consumerEnabled() || consumersStarted) {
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
                if (titleWorker != null) {
                    // Never prefetch titles into a foreground delivery slot.
                    containers.add(pushConsumer.start(topology.taskQueue(QaGenerationTopology.QA_TITLE, shard),
                            1, 1, this::processTitle));
                }
                if (modelHandler != null) {
                    for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
                        int concurrency = QaGenerationTopology.MODEL_GENERATE.equals(route)
                                ? limits.generateConcurrency() : limits.consumerConcurrency();
                        containers.add(pushConsumer.start(topology.taskQueue(route, shard),
                                concurrency, limits.consumerPrefetch(),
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
        if (!deadline.generationId().equals(envelope.sourceId())
                || !GenerationOutbox.deadlineId(envelope.sourceId(), deadline.deadlineEpochMs())
                        .equals(envelope.eventOrTaskId())) {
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
            return disposition(worker.processDeadline(deadline));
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
        if (envelope != null && QaGenerationTopology.MODEL_GENERATE.equals(route)
                && QaGenerationTopology.QA_TITLE_TYPE.equals(envelope.sourceType())) {
            return deliverTitle(envelope, route);
        }
        if (envelope == null || !commonEnvelope(envelope, route, QaGenerationTopology.MODEL_TASK_TYPE)) {
            return DeliveryDisposition.STALE;
        }
        return processModelStage(route, envelope);
    }

    private DeliveryDisposition processModelStage(String route, MessageEnvelope envelope) {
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

    DeliveryDisposition processTitle(ReceivedMessage message) {
        return deliverTitle(decode(message), QaGenerationTopology.QA_TITLE);
    }

    private DeliveryDisposition deliverTitle(MessageEnvelope envelope, String route) {
        if (envelope == null || !commonEnvelope(envelope, route, QaGenerationTopology.QA_TITLE_TYPE)
                || envelope.sourceVersion() != envelope.dispatchNo()
                || !envelope.sourceId().toString().equals(envelope.payloadRef())) {
            return DeliveryDisposition.STALE;
        }
        Optional<DeliveryDisposition> gate = deliveryGate(envelope);
        if (gate.isPresent()) {
            return gate.get();
        }
        if (titleWorker == null) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            return titleWorker.process(envelope.sourceId(), envelope.dispatchNo(), envelope.recoveryEpoch());
        } catch (RuntimeException failure) {
            LOG.warn("Title delivery will retry ({})", failure.getClass().getSimpleName());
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

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer.queueSubscriptions();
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
        return baseTaskEnvelope(envelope, QaGenerationTopology.QA_DEADLINE,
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
            case NOT_DUE -> DeliveryDisposition.DEFERRED;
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
        stopContainers();
        consumersStarted = false;
        consumeConnection.destroy();
    }
}
