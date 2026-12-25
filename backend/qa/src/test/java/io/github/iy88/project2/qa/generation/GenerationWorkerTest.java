package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GenerationWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository modelStages =
            mock(QaGenerationModelStageRepository.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final TransactionRunner transactions = java.util.function.Supplier::get;
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private QaGenerationEntity entity;
    private UUID sessionId;
    private UUID answerId;

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        entity = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, UUID.randomUUID(), answerId,
                UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW,
                DEFAULT_OPTIONS);
        when(mutations.lockForGeneration(sessionId, entity.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(entity.id())).thenReturn(List.of());
    }

    @Test
    void dispatchesOnlyPersistedQueryEmbeddingStageTaskInTransaction() {
        GenerationWorker worker = worker();

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(entity.id(), 0, 1, DEFAULT_OPTIONS.frozen()));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);
        assertThat(entity.state()).isEqualTo(GenerationState.RUNNING);
        assertThat(entity.stage()).isEqualTo(GenerationStage.QUERY_EMBEDDING);
        assertThat(entity.stageRevision()).isEqualTo(1);
        assertThat(entity.executionEpoch()).isEqualTo(1);
        ArgumentCaptor<QaGenerationModelStageEntity> saved =
                ArgumentCaptor.forClass(QaGenerationModelStageEntity.class);
        verify(modelStages).saveAndFlush(saved.capture());
        QaGenerationModelStageEntity stage = saved.getValue();
        assertThat(stage.route()).isEqualTo(QaGenerationTopology.MODEL_QUERY_EMBEDDING);
        assertThat(stage.taskState()).isEqualTo(QaGenerationModelStageEntity.TaskState.QUEUED);
        assertThat(stage.stageRevision()).isEqualTo(1);
        assertThat(stage.taskId()).isEqualTo(entity.activeModelTaskId());
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_QUERY_EMBEDDING),
                eq(new GenerationPayloads.ModelTask(stage.taskId(), stage.itemId(), 1, DEFAULT_OPTIONS.frozen())), eq(NOW));
    }

    @Test
    void duplicateInitialDeliveryIsStaleAndDispatchesNoSecondOutbound() {
        GenerationWorker worker = worker();
        worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1, DEFAULT_OPTIONS.frozen()));

        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1, DEFAULT_OPTIONS.frozen())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.STALE);
        verify(outbox).dispatchModelInTx(any(), any(), any());
    }

    @Test
    void dispatchesFrozenOptionsWithModelTaskForNonDefaultGeneration() {
        QaGenerationOptions.Resolved options = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF),
                QaGenerationOptions.Policy.dashScopeVerified());
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", NOW.plusSeconds(60),
                NOW, options);
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(mutations.lockForGeneration(sessionId, entity.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        GenerationWorker worker = worker();

        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1, options.frozen())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);

        ArgumentCaptor<QaGenerationModelStageEntity> saved =
                ArgumentCaptor.forClass(QaGenerationModelStageEntity.class);
        verify(modelStages).saveAndFlush(saved.capture());
        QaGenerationModelStageEntity stage = saved.getValue();
        assertThat(stage.stage()).isEqualTo(GenerationStage.PLAN);
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_GENERATE),
                eq(new GenerationPayloads.ModelTask(stage.taskId(), stage.itemId(), 1, options.frozen())), eq(NOW));
    }

    @Test
    void expiredDeadlineFailsClosedWithoutStageDispatch() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30),
                DEFAULT_OPTIONS);
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        GenerationWorker worker = worker();

        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1, DEFAULT_OPTIONS.frozen())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);
        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(modelStages, never()).saveAndFlush(any());
        verify(outbox, never()).dispatchModelInTx(any(), any(), any());
    }

    @Test
    void onlyTheDueAppointmentCanScheduleTheNextDeadline() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30),
                DEFAULT_OPTIONS);
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        assertThat(entity.startExecution(0, 1, NOW.minusSeconds(25), deadline)).isTrue();
        entity.progress(NOW.minusSeconds(5));
        entity.progress(NOW);
        GenerationWorker worker = worker();
        var first = new GenerationPayloads.Deadline(entity.id(), deadline.toEpochMilli());

        assertThat(worker.processDeadline(first)).isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);
        assertThat(worker.processDeadline(first)).isEqualTo(GenerationWorker.ProcessingOutcome.STALE);
        verify(outbox).scheduleDeadlineInTx(entity.id(), NOW.plusSeconds(29));
        assertThat(entity.intakeDeadline()).isEqualTo(deadline);
        assertThat(entity.state()).isEqualTo(GenerationState.RUNNING);
    }

    @Test
    void timeoutRecoveryCannotTurnAnOutputWriteFailureIntoSuccess() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30),
                DEFAULT_OPTIONS);
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(stream.canCompleteFromReceiptInTx(entity.id(), answerId)).thenReturn(true);
        doThrow(new IllegalStateException("seal failed")).when(stream)
                .appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        var deadlineEvent = new GenerationPayloads.Deadline(entity.id(), deadline.toEpochMilli());
        worker().processDeadline(deadlineEvent);
        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(mutations).completeInTx(entity.id(), answerId, "FAILED", "QA_OUTPUT_RECORD_FAILED", NOW);
    }

    @Test
    void timeoutWithoutReceiptFailsOnceAndDuplicateDeadlineIsNoOp() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30),
                DEFAULT_OPTIONS);
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(stream.committedTerminalInTx(entity.id(), answerId)).thenReturn(Optional.empty());
        GenerationWorker worker = worker();
        var payload = new GenerationPayloads.Deadline(entity.id(), deadline.toEpochMilli());

        assertThat(worker.processDeadline(payload)).isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);
        assertThat(worker.processDeadline(payload)).isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(stream).appendTerminalInTx(sessionId, answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
        verify(mutations).completeInTx(entity.id(), answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
    }

    private GenerationWorker worker() {
        return new GenerationWorker(transactions, generations, contexts, modelStages, outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);
    }
}
