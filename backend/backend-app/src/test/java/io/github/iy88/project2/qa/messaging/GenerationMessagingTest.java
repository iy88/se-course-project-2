package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

class GenerationMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000119");
    private static final QaGenerationOptions.Frozen FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final GenerationWorker worker = mock(GenerationWorker.class);
    private final ModelStageHandler modelHandler = mock(ModelStageHandler.class);
    private final QaTitleWorker titleWorker = mock(QaTitleWorker.class);
    private final QaGenerationTopology topology = new QaGenerationTopology(2);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final GenerationPayloadCodec payloads = new GenerationPayloadCodec();

    @Test
    void realDeliveryRejectsNonTestOrMismatchedBrokersBeforeConnecting() {
        for (String vhost : new String[] {null, "", "/", "project2", "sk03-", "sk03-other-it", "sk03-qa-it-../../"}) {
            assertThatThrownBy(() -> QaRabbitSettings.validateTarget("127.0.0.1", "5672", vhost, "5672", vhost))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> QaRabbitSettings.validateTarget("127.0.0.1", "5672", "sk03-ci", null, "sk03-qa-it-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QaRabbitSettings.validateTarget("127.0.0.1", "5672", "sk03-ci", "5673", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QaRabbitSettings.validateTarget("example.org", "5672", "sk03-ci", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        QaRabbitSettings.validateTarget("127.0.0.1", "5672", "sk03-ci", null, null);
        QaRabbitSettings.validateTarget("::1", "5672", "sk03-qa-it-a1", "5672", "sk03-qa-it-a1");
    }

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
    }

    @Test
    void consumesGenerationTaskAndMapsWorkerOutcomes() {
        UUID generationId = UUID.randomUUID();
        GenerationPayloads.GenerationTask task = new GenerationPayloads.GenerationTask(generationId, 3, 2,
                FROZEN);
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
        GenerationPayloads.GenerationTask task = new GenerationPayloads.GenerationTask(generationId, 1, 1,
                FROZEN);
        MessageEnvelope valid = generationEnvelope(generationId, 1, 1);
        MessageEnvelope tamperedPayload = new MessageEnvelope(valid.messageId(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_GENERATION_TYPE, generationId, 1, generationId,
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.QA_GENERATION, generationId), 1,
                payloads.encodeTask(new GenerationPayloads.GenerationTask(UUID.randomUUID(), 1, 1, FROZEN)),
                null, null);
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
                    UUID.randomUUID(), UUID.randomUUID(), 2, FROZEN);

            assertThat(messaging.processModel(route, received(modelEnvelope(route, task))))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(modelHandler).processModel(route, task);
        }
    }

    @Test
    void theDedicatedTitleConsumerChecksRoutePayloadAndRuntimeBeforeClaiming() {
        UUID taskId = UUID.randomUUID();
        String route = QaGenerationTopology.QA_TITLE;
        var message = received(titleEnvelope(route, taskId, 2, taskId.toString()));
        var messaging = new GenerationMessaging(runtime, topology, mock(CachingConnectionFactory.class),
                new GenerationMessaging.Limits(2, 1, 2), worker, modelHandler, titleWorker);
        assertThat(messaging.processModel(QaGenerationTopology.MODEL_GENERATE, message))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processTitle(received(titleEnvelope(taskId, 2, taskId.toString()))))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processTitle(received(titleEnvelope(route, taskId, 2, "wrong"))))
                .isEqualTo(DeliveryDisposition.STALE);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        assertThat(messaging.processTitle(message)).isEqualTo(DeliveryDisposition.DEFERRED);
        verifyNoInteractions(worker, modelHandler, titleWorker);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        when(titleWorker.process(taskId, 2, EPOCH)).thenReturn(DeliveryDisposition.PROCESSED);
        assertThat(messaging.processTitle(message)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(titleWorker).process(taskId, 2, EPOCH);
        verifyNoInteractions(worker, modelHandler);
    }

    @Test
    void consumesLegacyTitlesThroughModelGenerateAndPreservesWorkerDispositions() {
        UUID taskId = UUID.randomUUID();
        String route = QaGenerationTopology.MODEL_GENERATE;
        var message = received(titleEnvelope(taskId, 2, taskId.toString()));
        var messaging = new GenerationMessaging(runtime, topology, mock(CachingConnectionFactory.class),
                new GenerationMessaging.Limits(1, 1, 1), worker, modelHandler, titleWorker);
        when(titleWorker.process(taskId, 2, EPOCH)).thenReturn(DeliveryDisposition.PROCESSED,
                DeliveryDisposition.DUPLICATE, DeliveryDisposition.DEFERRED, DeliveryDisposition.STALE);

        assertThat(messaging.processModel(route, message)).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(messaging.processModel(route, message)).isEqualTo(DeliveryDisposition.DUPLICATE);
        assertThat(messaging.processModel(route, message)).isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(messaging.processModel(route, message)).isEqualTo(DeliveryDisposition.STALE);
        when(titleWorker.process(taskId, 2, EPOCH)).thenThrow(new IllegalStateException("transaction failed"));
        assertThat(messaging.processModel(route, message)).isEqualTo(DeliveryDisposition.DEFERRED);
        verifyNoInteractions(worker, modelHandler);
    }

    @Test
    void rejectsWrongTitleRoutePayloadAndEpochBeforeCallingTheWorker() {
        UUID taskId = UUID.randomUUID();
        String route = QaGenerationTopology.MODEL_GENERATE;
        var valid = received(titleEnvelope(taskId, 2, taskId.toString()));
        var messaging = new GenerationMessaging(runtime, topology, mock(CachingConnectionFactory.class),
                new GenerationMessaging.Limits(1, 1, 1), worker, modelHandler, titleWorker);

        assertThat(messaging.processModel(QaGenerationTopology.MODEL_RERANK, valid))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processModel(route, received(titleEnvelope(taskId, 2, UUID.randomUUID().toString()))))
                .isEqualTo(DeliveryDisposition.STALE);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        assertThat(messaging.processModel(route, valid)).isEqualTo(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
        assertThat(messaging.processModel(route, valid)).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(worker, modelHandler, titleWorker);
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
                UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
        String route = QaGenerationTopology.MODEL_RERANK;
        MessageEnvelope model = modelEnvelope(route, task);
        MessageEnvelope wrongPayload = new MessageEnvelope(model.messageId(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_TASK_TYPE, task.taskId(), 1, task.taskId(),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(route, task.taskId()), 1,
                payloads.encodeModelTask(new GenerationPayloads.ModelTask(
                        UUID.randomUUID(), task.itemId(), 1, FROZEN)), null, null);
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
                UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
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
                UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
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
    void recoversOverdueGenerationsAndTitlesIndependentlyFromWorkerRecoveryHint() {
        GenerationTimeoutScanner scanner = mock(GenerationTimeoutScanner.class);
        when(scanner.scan(10)).thenReturn(2);
        QaGenerationRecovery recovery = new QaGenerationRecovery(scanner, titleWorker, 10);

        recovery.recoveryRequested(new RecoveryRequested(EPOCH));
        verify(scanner).scan(10);
        verify(titleWorker).recover(10, EPOCH);

        when(scanner.scan(10)).thenThrow(new IllegalStateException("recovery unavailable"));
        UUID nextEpoch = UUID.randomUUID();
        recovery.recoveryRequested(new RecoveryRequested(nextEpoch));
        verify(titleWorker).recover(10, nextEpoch);
    }

    @Test
    void configurationRequiresRabbitBrokerConfiguration() {
        var configuration = new GenerationMessagingConfiguration();
        assertThatThrownBy(() -> configuration.generationMessaging(runtime, topology,
                consumerEnvironment(), provider(worker), provider(modelHandler), provider(titleWorker)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
    }

    @Test
    void configurationRequiresGenerationModelAndTitleWorkerBeans() {
        var configuration = new GenerationMessagingConfiguration();
        var environment = rabbitEnvironment();
        GenerationMessaging messaging = configuration.generationMessaging(runtime, topology,
                environment, provider(worker), provider(modelHandler), provider(titleWorker));
        assertThat(messaging.consumerEnabled()).isTrue();
        messaging.close();

        assertThatThrownBy(() -> configuration.generationMessaging(runtime, topology,
                environment, provider(null), provider(modelHandler), provider(titleWorker)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GenerationWorker");
        assertThatThrownBy(() -> configuration.generationMessaging(runtime, topology,
                environment, provider(worker), provider(null), provider(titleWorker)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ModelStageHandler");
        assertThatThrownBy(() -> configuration.generationMessaging(runtime, topology,
                environment, provider(worker), provider(modelHandler), provider(null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("QaTitleWorker");
        assertThatThrownBy(() -> configuration.qaGenerationRecovery(provider(null), titleWorker, environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GenerationTimeoutScanner");
    }

    @Test
    void messagingWiringIsWorkerRoleOnly() {
        var roleOnly = new ApplicationContextRunner()
                .withUserConfiguration(GenerationMessagingConfiguration.class)
                .withPropertyValues("APP_ROLE=api");
        roleOnly.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(GenerationMessaging.class);
            assertThat(context).doesNotHaveBean(QaGenerationRecovery.class);
        });

        var workerContext = new ApplicationContextRunner()
                .withUserConfiguration(GenerationMessagingConfiguration.class)
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(QaGenerationTopology.class, () -> topology)
                .withBean(GenerationWorker.class, () -> this.worker)
                .withBean(ModelStageHandler.class, () -> modelHandler)
                .withBean(QaTitleWorker.class, () -> titleWorker)
                .withBean(GenerationTimeoutScanner.class, () -> mock(GenerationTimeoutScanner.class))
                .withPropertyValues("APP_ROLE=worker",
                        "QA_GENERATION_MQ_CONSUMER_CONCURRENCY=2", "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY=8",
                        "QA_GENERATION_MQ_CONSUMER_PREFETCH=1", "QA_GENERATION_RECOVERY_SCAN_LIMIT=100",
                        "QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS=3000",
                        "RABBITMQ_HOST=127.0.0.1", "RABBITMQ_PORT=5672",
                        "RABBITMQ_VHOST=/synthetic", "RABBITMQ_CONSUMER_USERNAME=synthetic-consumer",
                        "RABBITMQ_CONSUMER_PASSWORD=synthetic-password");
        workerContext.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(GenerationMessaging.class);
            assertThat(context).hasSingleBean(QaGenerationRecovery.class);
            assertThat(context).doesNotHaveBean(io.github.iy88.project2.core.async.outbox.OutboxPublisher.class);
            assertThat(context).doesNotHaveBean(io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher.class);
            assertThat(context).doesNotHaveBean(io.github.iy88.project2.postgresql.PostgresNotificationListener.class);
        });
        new ApplicationContextRunner()
                .withUserConfiguration(GenerationMessagingConfiguration.class)
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(QaGenerationTopology.class, () -> topology)
                .withPropertyValues("APP_ROLE=worker",
                        "QA_GENERATION_MQ_CONSUMER_CONCURRENCY=2", "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY=8",
                        "QA_GENERATION_MQ_CONSUMER_PREFETCH=1", "QA_GENERATION_RECOVERY_SCAN_LIMIT=100",
                        "QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS=3000",
                        "RABBITMQ_HOST=127.0.0.1", "RABBITMQ_PORT=5672",
                        "RABBITMQ_VHOST=/synthetic", "RABBITMQ_CONSUMER_USERNAME=synthetic-consumer",
                        "RABBITMQ_CONSUMER_PASSWORD=synthetic-password")
                .run(context -> assertThat(context).hasFailed());
    }

    private GenerationMessaging messaging(GenerationWorker generationWorker) {
        return messaging(generationWorker, null);
    }

    private GenerationMessaging messaging(GenerationWorker generationWorker, ModelStageHandler handler) {
        return new GenerationMessaging(runtime, topology, mock(CachingConnectionFactory.class),
                new GenerationMessaging.Limits(1, 1, 1), generationWorker, handler, null);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private MessageEnvelope generationEnvelope(UUID generationId, long stageRevision, int dispatchNo) {
        String payload = payloads.encodeTask(
                new GenerationPayloads.GenerationTask(generationId, stageRevision, dispatchNo, FROZEN));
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
                QaGenerationTopology.QA_DEADLINE_TYPE, generationId, 1, GenerationOutbox.deadlineId(generationId, deadlineEpochMs),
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

    private MessageEnvelope titleEnvelope(UUID taskId, int dispatchNo, String payloadRef) {
        return titleEnvelope(QaGenerationTopology.MODEL_GENERATE, taskId, dispatchNo, payloadRef);
    }

    private MessageEnvelope titleEnvelope(String route, UUID taskId, int dispatchNo, String payloadRef) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.QA_TITLE_TYPE, taskId, dispatchNo, taskId,
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(route, taskId),
                dispatchNo, payloadRef, null, null);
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

    @Test
    void consumerCountsAndPrefetchAreIndependentAndRequired() {
        var limits = GenerationMessagingConfiguration.limits(consumerEnvironment());
        assertThat(limits).isEqualTo(new GenerationMessaging.Limits(2, 1, 8));
        for (var key : java.util.List.of("QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
                "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", "QA_GENERATION_MQ_CONSUMER_PREFETCH")) {
            var env = consumerEnvironment();
            env.setProperty(key, "");
            assertThatThrownBy(() -> GenerationMessagingConfiguration.limits(env))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining(key);
            env.setProperty(key, "0");
            assertThatThrownBy(() -> GenerationMessagingConfiguration.limits(env))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(key);
        }
        var missing = new MockEnvironment()
                .withProperty("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", "2")
                .withProperty("QA_GENERATION_MQ_CONSUMER_PREFETCH", "1");
        assertThatThrownBy(() -> GenerationMessagingConfiguration.limits(missing))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY");
    }

    private static MockEnvironment consumerEnvironment() {
        return new MockEnvironment()
                .withProperty("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", "2")
                .withProperty("QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", "8")
                .withProperty("QA_GENERATION_MQ_CONSUMER_PREFETCH", "1")
                .withProperty("QA_GENERATION_RECOVERY_SCAN_LIMIT", "100")
                .withProperty("QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS", "3000");
    }

    private static MockEnvironment rabbitEnvironment() {
        return consumerEnvironment()
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "synthetic-consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "synthetic-password");
    }
}
