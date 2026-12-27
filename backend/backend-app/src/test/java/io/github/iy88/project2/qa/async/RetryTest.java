package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationTerminalFinalizer;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RetryTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());
    private final AtomicReference<Instant> current = new AtomicReference<>(NOW);
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    };
    private final TransactionRunner transactions = java.util.function.Supplier::get;
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final Map<UUID, QaGenerationModelStageEntity> stageRows = new LinkedHashMap<>();
    private UUID sessionId;
    private UUID actorId;
    private UUID questionId;
    private UUID answerId;
    private UUID taskId;
    private UUID itemId;
    private QaGenerationEntity generation;

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        taskId = UUID.randomUUID();
        itemId = UUID.randomUUID();
    }

    @Test
    void retryableFailureWithoutStreamCommitSchedulesDelayedNewGenerationAttempt() {
        QaStageClaim claim = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(120));

        persistence(3, Duration.ofSeconds(5)).finish(claim,
                QaStageOutcome.failed("PROVIDER_TRANSIENT", true));

        assertThat(generation.state()).isEqualTo(GenerationState.QUEUED);
        assertThat(generation.dispatchNo()).isEqualTo(2);
        assertThat(generation.executionEpoch()).isEqualTo(1);
        assertThat(stageRows.get(taskId).taskState()).isEqualTo(TaskState.FAILED);
        assertThat(stageRows.get(taskId).failureCode()).isEqualTo("PROVIDER_TRANSIENT");
        verify(outbox).dispatchGenerationInTx(generation.id(), 1, 2, NOW.plusSeconds(5), generation.generationOptions().frozen());
        verify(outbox, never()).completeModelInTx(any(), any());
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
    }

    @Test
    void providerRetryAfterIsRespectedWithinDeadline() {
        QaStageClaim claim = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(120));

        persistence(3, Duration.ofSeconds(5)).finish(claim,
                QaStageOutcome.failed("PROVIDER_RATE_LIMITED", true, NOW.plusSeconds(17)));

        assertThat(generation.state()).isEqualTo(GenerationState.QUEUED);
        assertThat(generation.dispatchNo()).isEqualTo(2);
        verify(outbox).dispatchGenerationInTx(generation.id(), 1, 2, NOW.plusSeconds(17), generation.generationOptions().frozen());
    }

    @Test
    void localRetryBackoffGrowsExponentiallyWithDeterministicJitter() {
        UUID id = UUID.fromString("50000000-0000-4000-8000-000000000001");
        assertThat(QaStagePersistence.retryBackoff(Duration.ofSeconds(5), 1, id))
                .isEqualTo(Duration.ofSeconds(5));
        Duration second = QaStagePersistence.retryBackoff(Duration.ofSeconds(5), 2, id);
        Duration third = QaStagePersistence.retryBackoff(Duration.ofSeconds(5), 3, id);
        assertThat(second).isBetween(Duration.ofSeconds(10), Duration.ofMillis(12_500));
        assertThat(third).isBetween(Duration.ofSeconds(20), Duration.ofMillis(25_000));
        assertThat(QaStagePersistence.retryBackoff(Duration.ofSeconds(5), 2, id)).isEqualTo(second);
        assertThat(QaStagePersistence.retryBackoff(Duration.ofSeconds(5), 60, id))
                .isPositive();
    }

    @Test
    void terminalCompletionClearsWorkingPayloadOnceAndDuplicateReceiptIsNoOp() {
        QaStageClaim claim = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(120),
                GenerationStage.GENERATE, QaGenerationTopology.MODEL_GENERATE);
        QaStagePersistence persistence = persistence(3, Duration.ofSeconds(5));
        persistence.finish(claim, QaStageOutcome.succeeded("fp", "ref", "{\"vector\":[1]}"));

        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                taskId, generation.id(), "SUCCEEDED", "ref");
        persistence.applyCompletion(completed);
        persistence.applyCompletion(completed);

        assertThat(generation.state()).isEqualTo(GenerationState.COMPLETED);
        verify(stageStore).clearResultPayloads(generation.id(), NOW);
        verify(outbox, org.mockito.Mockito.times(1)).completeModelInTx(any(), eq(NOW));
    }

    @Test
    void timeoutFinalizationClearsWorkingPayloadAfterTerminalState() {
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW, NOW.minusSeconds(1),
                DEFAULT_OPTIONS);
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        GenerationWorker worker = new GenerationWorker(transactions, generations, contexts, stageStore,
                outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);

        GenerationWorker.ProcessingOutcome outcome = worker.processDeadline(
                new GenerationPayloads.Deadline(generation.id(), NOW.toEpochMilli()));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);
        assertThat(generation.state()).isEqualTo(GenerationState.FAILED);
        verify(stageStore).clearResultPayloads(generation.id(), NOW);
    }

    @Test
    void unknownOrNonRetryableFailureNeverSchedulesRetry() {
        QaStageClaim claim = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(120));

        persistence(3, Duration.ofSeconds(5)).finish(claim,
                QaStageOutcome.failed("QA_GENERATION_FAILED", false));

        assertThat(generation.state()).isEqualTo(GenerationState.RUNNING);
        assertThat(generation.dispatchNo()).isEqualTo(1);
        verify(outbox, never()).dispatchGenerationInTx(any(), anyLong(), anyInt(), any(), any());
        verify(outbox).completeModelInTx(any(), eq(NOW));
    }

    @Test
    void visibleStreamCommitBlocksRetryAndKeepsCommittedContent() {
        QaStageClaim claim = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(120));
        assertThat(generation.recordCommittedBatch(generation.streamAttemptId(),
                generation.streamProducerExecutionEpoch(), 1)).isTrue();

        persistence(3, Duration.ofSeconds(5)).finish(claim,
                QaStageOutcome.failed("PROVIDER_TRANSIENT", true));

        assertThat(generation.state()).isEqualTo(GenerationState.RUNNING);
        assertThat(generation.dispatchNo()).isEqualTo(1);
        verify(outbox, never()).dispatchGenerationInTx(any(), anyLong(), anyInt(), any(), any());
        verify(outbox).completeModelInTx(any(), eq(NOW));
    }

    @Test
    void maxAttemptsAndTotalDeadlineBoundRetryScheduling() {
        QaStageClaim exhausted = claim(1, Duration.ofSeconds(5), NOW.plusSeconds(120));
        persistence(1, Duration.ofSeconds(5)).finish(exhausted,
                QaStageOutcome.failed("PROVIDER_TRANSIENT", true));
        assertThat(generation.state()).isEqualTo(GenerationState.RUNNING);
        verify(outbox, never()).dispatchGenerationInTx(any(), anyLong(), anyInt(), any(), any());

        setUp();
        QaStageClaim nearDeadline = claim(3, Duration.ofSeconds(5), NOW.plusSeconds(3));
        persistence(3, Duration.ofSeconds(5)).finish(nearDeadline,
                QaStageOutcome.failed("PROVIDER_TRANSIENT", true));
        assertThat(generation.state()).isEqualTo(GenerationState.RUNNING);
        verify(outbox, never()).dispatchGenerationInTx(any(), anyLong(), anyInt(), any(), any());
    }

    @Test
    void overdueCompletionReceiptPrefersImmutableCompletionCredential() {
        QaStageClaim claim = claim(1, Duration.ofSeconds(1), NOW.plusSeconds(120));
        persistence(1, Duration.ofSeconds(1)).finish(claim,
                QaStageOutcome.succeeded("fp", "ref", "{}"));
        current.set(NOW.plusSeconds(121));
        when(stream.canCompleteFromReceiptInTx(generation.id(), answerId)).thenReturn(true);

        persistence(1, Duration.ofSeconds(1)).applyCompletion(new GenerationPayloads.ModelCompleted(
                taskId, generation.id(), "SUCCEEDED", "ref"));

        assertThat(generation.state()).isEqualTo(GenerationState.COMPLETED);
        verify(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW.plusSeconds(121));
        verify(mutations).completeInTx(generation.id(), answerId, "COMPLETED", null, NOW.plusSeconds(121));
    }

    @Test
    void overdueCompletionReceiptWithoutCredentialFailsTimeout() {
        QaStageClaim claim = claim(1, Duration.ofSeconds(1), NOW.plusSeconds(120));
        persistence(1, Duration.ofSeconds(1)).finish(claim,
                QaStageOutcome.succeeded("fp", "ref", "{}"));
        current.set(NOW.plusSeconds(121));

        persistence(1, Duration.ofSeconds(1)).applyCompletion(new GenerationPayloads.ModelCompleted(
                taskId, generation.id(), "SUCCEEDED", "ref"));

        assertThat(generation.state()).isEqualTo(GenerationState.FAILED);
        verify(stream).appendTerminalInTx(sessionId, answerId, "FAILED",
                GenerationTerminalFinalizer.TIMEOUT_CODE, NOW.plusSeconds(121));
    }

    @Test
    void generationWorkerResumesFailedStageForNewAttempt() {
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(120), NOW,
                DEFAULT_OPTIONS);
        UUID failedTask = UUID.randomUUID();
        assertThat(generation.startExecution(0, 1, NOW, NOW.plusSeconds(60))).isTrue();
        assertThat(generation.advanceStage(GenerationStage.RERANK, failedTask, 0, null)).isTrue();
        assertThat(generation.planRetry(1, 1, NOW.plusSeconds(5))).isTrue();
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        GenerationWorker worker = new GenerationWorker(transactions, generations, contexts, stageStore,
                outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(generation.id(), 1, 2, DEFAULT_OPTIONS.frozen()));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);
        assertThat(generation.state()).isEqualTo(GenerationState.RUNNING);
        assertThat(generation.stage()).isEqualTo(GenerationStage.RERANK);
        assertThat(generation.stageRevision()).isEqualTo(2);
        assertThat(generation.executionEpoch()).isEqualTo(2);
        assertThat(generation.dispatchNo()).isEqualTo(2);
        assertThat(generation.activeModelTaskId()).isNotEqualTo(failedTask);
        org.mockito.ArgumentCaptor<QaGenerationModelStageEntity> saved =
                org.mockito.ArgumentCaptor.forClass(QaGenerationModelStageEntity.class);
        verify(stageStore).saveAndFlush(saved.capture());
        assertThat(saved.getValue().stage()).isEqualTo(GenerationStage.RERANK);
        assertThat(saved.getValue().route()).isEqualTo(QaGenerationTopology.MODEL_RERANK);
        assertThat(saved.getValue().executionEpoch()).isEqualTo(2);
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_RERANK),
                eq(new GenerationPayloads.ModelTask(saved.getValue().taskId(), saved.getValue().itemId(), 1,
                        DEFAULT_OPTIONS.frozen())),
                eq(NOW));
    }

    @Test
    void generationWorkerRetryReusesFrozenOptionsWithoutReResolvingThePolicy() {
        QaGenerationOptions.Resolved options = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, null),
                QaGenerationOptions.Policy.dashScopeVerified());
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(120), NOW,
                options);
        UUID failedTask = UUID.randomUUID();
        assertThat(generation.startExecution(0, 1, NOW, NOW.plusSeconds(60))).isTrue();
        assertThat(generation.advanceStage(GenerationStage.RERANK, failedTask, 0, null)).isTrue();
        assertThat(generation.planRetry(1, 1, NOW.plusSeconds(5))).isTrue();
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        GenerationWorker worker = new GenerationWorker(transactions, generations, contexts, stageStore,
                outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(generation.id(), 1, 2, options.frozen()));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);
        assertThat(options.effective().thinkingLevel()).isEqualTo("MEDIUM");
        org.mockito.ArgumentCaptor<QaGenerationModelStageEntity> saved =
                org.mockito.ArgumentCaptor.forClass(QaGenerationModelStageEntity.class);
        verify(stageStore).saveAndFlush(saved.capture());
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_RERANK),
                eq(new GenerationPayloads.ModelTask(saved.getValue().taskId(), saved.getValue().itemId(), 1,
                        options.frozen())), eq(NOW));
    }

    private QaStagePersistence persistence(int maxAttempts, Duration retryDelay) {
        return new QaStagePersistence(transactions, generations, contexts, stageStore, mutations, stream,
                outbox, clock, maxAttempts, retryDelay);
    }

    private QaStageClaim claim(int maxAttempts, Duration retryDelay, Instant deadline) {
        return claim(maxAttempts, retryDelay, deadline, GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING);
    }

    private QaStageClaim claim(int maxAttempts, Duration retryDelay, Instant deadline,
            GenerationStage stage, String route) {
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, UUID.randomUUID(), "hash", deadline, NOW, DEFAULT_OPTIONS);
        Instant executionDeadline = NOW.plusSeconds(60).isAfter(deadline) ? deadline : NOW.plusSeconds(60);
        assertThat(generation.startExecution(0, 1, NOW, executionDeadline)).isTrue();
        assertThat(generation.advanceStage(stage, taskId, 0, null)).isTrue();
        QaGenerationModelStageEntity stageEntity = QaGenerationModelStageEntity.queued(taskId, itemId,
                generation.id(), 1, stage, route, 1, NOW);
        stageRows.clear();
        stageRows.put(taskId, stageEntity);
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(stageStore.findStagePath(any())).thenAnswer(invocation ->
                Optional.ofNullable(stageRows.get(invocation.getArgument(0)))
                        .map(row -> new QaGenerationModelStageRepository.StagePath(
                                row.generationId(), sessionId, actorId, questionId, answerId)));
        when(stageStore.findLockedByTaskId(any())).thenAnswer(invocation ->
                Optional.ofNullable(stageRows.get(invocation.getArgument(0))));
        org.mockito.Mockito.doAnswer(invocation -> {
            QaGenerationModelStageEntity saved = invocation.getArgument(0);
            stageRows.put(saved.taskId(), saved);
            return saved;
        }).when(stageStore).saveAndFlush(any());
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generation.id())).thenReturn(List.of());
        when(mutations.lockStagePath(sessionId, actorId, questionId, answerId)).thenReturn(true);
        QaStagePersistence persistence = persistence(maxAttempts, retryDelay);
        QaStageClaim claim = persistence.begin(route,
                new GenerationPayloads.ModelTask(taskId, itemId, 1, generation.generationOptions().frozen()));
        assertThat(claim).isNotNull();
        return claim;
    }
}
