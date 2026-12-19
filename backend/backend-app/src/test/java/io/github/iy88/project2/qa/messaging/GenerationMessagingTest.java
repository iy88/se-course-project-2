package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

class GenerationMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000119");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final GenerationWorker worker = mock(GenerationWorker.class);
    private final ModelStageHandler modelHandler = mock(ModelStageHandler.class);
    private final QaGenerationTopology topology = new QaGenerationTopology(2);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final GenerationPayloadCodec payloads = new GenerationPayloadCodec();

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
    }

    @Test
    void consumesGenerationTaskAndMapsWorkerOutcomes() {
        UUID generationId = UUID.randomUUID();
        GenerationPayloads.GenerationTask task = new GenerationPayloads.GenerationTask(generationId, 3, 2);
        when(worker.processTask(task)).thenReturn(GenerationWorker.ProcessingOutcome.PROCESSED);
        GenerationMessaging messaging = messaging(worker);

        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 3, 2))))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        verify(worker).processTask(task);

        when(worker.processTask(task)).thenReturn(GenerationWorker.ProcessingOutcome.RETRY_SCHEDULED);
        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 3, 2))))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        when(worker.processTask(task)).thenReturn(GenerationWorker.ProcessingOutcome.STALE);
        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 3, 2))))
                .isEqualTo(DeliveryDisposition.STALE);
        when(worker.processTask(task)).thenReturn(GenerationWorker.ProcessingOutcome.SKIPPED);
        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 3, 2))))
                .isEqualTo(DeliveryDisposition.STALE);
    }

    @Test
    void rejectsMismatchedOrMalformedGenerationEnvelopesWithoutCallingWorker() {
        UUID generationId = UUID.randomUUID();
        GenerationMessaging messaging = messaging(worker);
        GenerationPayloads.GenerationTask task = new GenerationPayloads.GenerationTask(generationId, 1, 1);
        MessageEnvelope valid = generationEnvelope(generationId, 1, 1);
        MessageEnvelope tamperedPayload = new MessageEnvelope(valid.messageId(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_GENERATION_TYPE, generationId, 1, generationId,
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.QA_GENERATION, generationId), 1,
                payloads.encodeTask(new GenerationPayloads.GenerationTask(UUID.randomUUID(), 1, 1)), null, null);
        MessageEnvelope wrongRoute = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_GENERATION_TYPE, generationId, 1, generationId,
                QaGenerationTopology.TASK_EXCHANGE, "qa.generation.other", 1,
                payloads.encodeTask(task), null, null);

        assertThat(messaging.processGeneration(new ReceivedMessage(valid.messageId(), false,
                new byte[] {1, 2, 3}))).isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processGeneration(new ReceivedMessage(UUID.randomUUID(), false,
                codec.encode(valid)))).isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processGeneration(received(tamperedPayload)))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processGeneration(received(wrongRoute))).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(worker);
    }

    @Test
    void appliesRuntimeRecoveryEpochAndGateToDeliveries() {
        UUID generationId = UUID.randomUUID();
        GenerationMessaging messaging = messaging(worker);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 0, 1))))
                .isEqualTo(DeliveryDisposition.DEFERRED);

        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
        assertThat(messaging.processGeneration(received(generationEnvelope(generationId, 0, 1))))
                .isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(worker);
    }

    @Test
    void consumesDeadlineThroughTimeoutScannerAndMapsOutcome() {
        UUID generationId = UUID.randomUUID();
        long deadline = NOW.toEpochMilli();
        GenerationPayloads.Deadline payload = new GenerationPayloads.Deadline(generationId, deadline);
        when(worker.processDeadline(payload)).thenReturn(GenerationWorker.ProcessingOutcome.TIMED_OUT);
        GenerationMessaging messaging = messaging(worker);

        assertThat(messaging.processDeadline(received(deadlineEnvelope(generationId, deadline))))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        when(worker.processDeadline(payload)).thenReturn(GenerationWorker.ProcessingOutcome.SKIPPED);
        assertThat(messaging.processDeadline(received(deadlineEnvelope(generationId, deadline))))
                .isEqualTo(DeliveryDisposition.STALE);
        verify(worker, times(2)).processDeadline(payload);
    }

    @Test
    void consumesAllModelTaskRoutesAndDispatchesThemToTheStageHandler() {
        GenerationMessaging messaging = messaging(null, modelHandler);
        for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
            GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                    UUID.randomUUID(), UUID.randomUUID(), 2);

            assertThat(messaging.processModel(route, received(modelEnvelope(route, task))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(modelHandler).processModel(route, task);
        }
    }

    @Test
    void consumesCompletedReceiptAndDeliversDuplicateReceiptsWithoutAckFailure() {
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", "result-1");
        GenerationMessaging messaging = messaging(null, modelHandler);
        ReceivedMessage first = received(completedEnvelope(completed));
        ReceivedMessage duplicate = received(completedEnvelope(completed));

        assertThat(messaging.processCompleted(first)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(messaging.processCompleted(duplicate)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(modelHandler, times(2)).processCompleted(completed);
    }

    @Test
    void rejectsMalformedOrMismatchedModelAndCompletionEnvelopes() {
        GenerationMessaging messaging = messaging(null, modelHandler);
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                UUID.randomUUID(), UUID.randomUUID(), 1);
        String route = QaGenerationTopology.MODEL_RERANK;
        MessageEnvelope model = modelEnvelope(route, task);
        MessageEnvelope wrongPayload = new MessageEnvelope(model.messageId(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_TASK_TYPE, task.taskId(), 1, task.taskId(),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(route, task.taskId()), 1,
                payloads.encodeModelTask(new GenerationPayloads.ModelTask(
                        UUID.randomUUID(), task.itemId(), 1)), null, null);
        MessageEnvelope wrongRoute = new MessageEnvelope(model.messageId(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_TASK_TYPE, task.taskId(), 1, task.taskId(),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.MODEL_GENERATE, task.taskId()), 1,
                payloads.encodeModelTask(task), null, null);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                UUID.randomUUID(), UUID.randomUUID(), "FAILED", null);
        MessageEnvelope completion = completedEnvelope(completed);
        MessageEnvelope mismatchedCompletion = new MessageEnvelope(completion.messageId(), EPOCH,
                MessageKind.TASK, QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_COMPLETED_TYPE, UUID.randomUUID(), 1, completed.taskId(),
                QaGenerationTopology.TASK_EXCHANGE, completion.routingKey(), 1, completion.payloadRef(),
                null, null);

        assertThat(messaging.processModel(QaGenerationTopology.QA_GENERATION, received(model)))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processModel(route, received(wrongPayload)))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processModel(route, received(wrongRoute)))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processCompleted(received(mismatchedCompletion)))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processCompleted(new ReceivedMessage(UUID.randomUUID(), false,
                new byte[] {1, 2, 3}))).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(modelHandler);
    }

    @Test
    void defersModelAndCompletionFailuresForBrokerRetry() {
        String route = QaGenerationTopology.MODEL_GENERATE;
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                UUID.randomUUID(), UUID.randomUUID(), 1);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", "result-1");
        doThrow(new IllegalStateException("transient")).when(modelHandler).processModel(route, task);
        doThrow(new IllegalStateException("transient")).when(modelHandler).processCompleted(completed);
        GenerationMessaging messaging = messaging(null, modelHandler);

        assertThat(messaging.processModel(route, received(modelEnvelope(route, task))))
                .isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(messaging.processCompleted(received(completedEnvelope(completed))))
                .isEqualTo(DeliveryDisposition.DEFERRED);
    }

    @Test
    void defersModelDeliveriesWithoutAHandlerAndAppliesRuntimeGate() {
        String route = QaGenerationTopology.MODEL_QUERY_EMBEDDING;
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                UUID.randomUUID(), UUID.randomUUID(), 1);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                UUID.randomUUID(), UUID.randomUUID(), "FAILED", null);
        GenerationMessaging disabled = messaging(null, null);
        assertThat(disabled.consumerEnabled()).isFalse();
        assertThat(disabled.processModel(route, received(modelEnvelope(route, task))))
                .isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(disabled.processCompleted(received(completedEnvelope(completed))))
                .isEqualTo(DeliveryDisposition.DEFERRED);

        GenerationMessaging messaging = messaging(null, modelHandler);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        assertThat(messaging.processModel(route, received(modelEnvelope(route, task))))
                .isEqualTo(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
        assertThat(messaging.processCompleted(received(completedEnvelope(completed))))
                .isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(modelHandler);
    }

    @Test
    void recoversOverdueGenerationsWithinConfiguredLimit() {
        when(worker.scanTimeouts(10)).thenReturn(2);
        GenerationMessaging messaging = messaging(worker);

        assertThat(messaging.consumerEnabled()).isTrue();
        assertThat(messaging.scanTimeouts()).isEqualTo(2);
        verify(worker).scanTimeouts(10);

        GenerationMessaging disabled = messaging(null);
        assertThat(disabled.consumerEnabled()).isFalse();
        assertThat(disabled.scanTimeouts()).isZero();
        assertThat(disabled.processGeneration(received(generationEnvelope(UUID.randomUUID(), 0, 1))))
                .isEqualTo(DeliveryDisposition.DEFERRED);
    }

    @Test
    void publishesOnlyQaOwnedTaskAndEventRoutes() {
        when(outbox.nextPendingAt(eq(EPOCH), any(OutboxRoute.class))).thenReturn(Optional.of(NOW));
        when(outbox.due(eq(EPOCH), any(OutboxRoute.class), anyInt(), eq(NOW))).thenReturn(List.of());
        GenerationMessaging messaging = messaging(worker);
        List<OutboxRoute> routes = new ArrayList<>(topology.ownedTaskRoutes());
        routes.addAll(topology.ownedEventRoutes());

        messaging.publishDue();

        for (OutboxRoute route : routes) {
            verify(outbox).due(EPOCH, route, 20, NOW);
        }
        verify(outbox, times(routes.size())).due(eq(EPOCH), any(OutboxRoute.class), anyInt(), eq(NOW));
        verify(outbox, never()).due(eq(EPOCH), eq(new OutboxRoute("project2.task", "material.extract")),
                anyInt(), eq(NOW));
    }

    @Test
    void configurationRequiresRabbitBrokerConfiguration() {
        var configuration = new GenerationMessagingConfiguration();
        assertThatThrownBy(() -> configuration.generationMessaging(outbox, runtime, topology, CLOCK,
                new MockEnvironment(), mock(DataSource.class), provider(worker), provider(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
    }

    @Test
    void configurationDisablesConsumptionWithoutTheProvidedWorkerBean() {
        var configuration = new GenerationMessagingConfiguration();
        var environment = rabbitEnvironment();
        GenerationMessaging withWorker = configuration.generationMessaging(outbox, runtime, topology,
                CLOCK, environment, mock(DataSource.class), provider(worker), provider(null));
        GenerationMessaging withoutWorker = configuration.generationMessaging(outbox, runtime, topology,
                CLOCK, environment, mock(DataSource.class), provider(null), provider(null));
        GenerationMessaging withModelHandler = configuration.generationMessaging(outbox, runtime, topology,
                CLOCK, environment, mock(DataSource.class), provider(null), provider(modelHandler));

        assertThat(withWorker.consumerEnabled()).isTrue();
        assertThat(withoutWorker.consumerEnabled()).isFalse();
        assertThat(withModelHandler.consumerEnabled()).isTrue();
        withWorker.close();
        withoutWorker.close();
        withModelHandler.close();
    }

    private GenerationMessaging messaging(GenerationWorker generationWorker) {
        return messaging(generationWorker, null);
    }

    private GenerationMessaging messaging(GenerationWorker generationWorker, ModelStageHandler handler) {
        return new GenerationMessaging(outbox, runtime, topology, CLOCK, mock(CachingConnectionFactory.class),
                mock(CachingConnectionFactory.class), Duration.ofSeconds(3),
                new GenerationMessaging.Limits(20, 1, 1, 10), mock(DataSource.class), generationWorker, handler);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private MessageEnvelope generationEnvelope(UUID generationId, long stageRevision, int dispatchNo) {
        String payload = payloads.encodeTask(
                new GenerationPayloads.GenerationTask(generationId, stageRevision, dispatchNo));
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_GENERATION_TYPE, generationId, stageRevision, generationId,
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.QA_GENERATION, generationId),
                dispatchNo, payload, null, null);
    }

    private MessageEnvelope deadlineEnvelope(UUID generationId, long deadlineEpochMs) {
        String payload = payloads.encodeDeadline(new GenerationPayloads.Deadline(generationId, deadlineEpochMs));
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_DEADLINE_TYPE, generationId, 1, GenerationOutbox.deadlineId(generationId),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.QA_DEADLINE, generationId),
                1, payload, null, null);
    }

    private MessageEnvelope modelEnvelope(String route, GenerationPayloads.ModelTask task) {
        String payload = payloads.encodeModelTask(task);
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_TASK_TYPE, task.taskId(), task.dispatchNo(), task.taskId(),
                QaGenerationTopology.TASK_EXCHANGE, topology.taskRoutingKey(route, task.taskId()),
                task.dispatchNo(), payload, null, null);
    }

    private MessageEnvelope completedEnvelope(GenerationPayloads.ModelCompleted completed) {
        String payload = payloads.encodeModelCompleted(completed);
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_COMPLETED_TYPE, completed.businessRef(), 1, GenerationOutbox.completionId(completed.taskId()),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.MODEL_COMPLETED_QA, completed.businessRef()),
                1, payload, null, null);
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }

    private static MockEnvironment rabbitEnvironment() {
        return new MockEnvironment()
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_PUBLISHER_USERNAME", "synthetic-publisher")
                .withProperty("RABBITMQ_PUBLISHER_PASSWORD", "synthetic-password")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "synthetic-consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "synthetic-password");
    }
}
