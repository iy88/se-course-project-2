package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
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
import org.mockito.InOrder;
import org.springframework.data.domain.Pageable;

class GenerationWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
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
                UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW);
        when(mutations.lockForGeneration(sessionId, entity.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(entity.id())).thenReturn(List.of());
    }

    @Test
    void claimsThenRunsWorkOutsideTransactionAndCompletesWithLockOrder() {
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(entity.id(), 0, 1));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);
        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(entity.executionEpoch()).isEqualTo(1);
        verify(mutations, org.mockito.Mockito.times(2)).lockForGeneration(sessionId, entity.id(), answerId);
        verify(mutations).completeInTx(entity.id(), answerId, "COMPLETED", null, NOW);
        verify(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        InOrder order = inOrder(mutations, generations, stream);
        order.verify(mutations).lockForGeneration(sessionId, entity.id(), answerId);
        order.verify(generations).findLocked(entity.id(), sessionId);
    }

    @Test
    void lateExecutionEpochCannotWriteTerminalState() {
        GenerationWorker worker = worker(context -> {
            // Simulate a new real execution taking over before the old callback returns.
            assertThat(entity.startExecution(0, 1, NOW, NOW.plusSeconds(10))).isTrue();
            return GenerationWorkResult.completed();
        });

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(entity.id(), 0, 1));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.STALE);
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
        verify(mutations, never()).completeInTx(any(), any(), any(), any(), any());
    }

    @Test
    void safeRetryWaitsWithNextDispatchAndNeverRetriesAfterVisibleOutput() {
        GenerationWorker worker = worker(context -> GenerationWorkResult.retryable("PROVIDER_TRANSIENT"));

        GenerationWorker.ProcessingOutcome outcome = worker.processTask(
                new GenerationPayloads.GenerationTask(entity.id(), 0, 1));

        assertThat(outcome).isEqualTo(GenerationWorker.ProcessingOutcome.RETRY_SCHEDULED);
        assertThat(entity.state()).isEqualTo(GenerationState.QUEUED);
        assertThat(entity.dispatchNo()).isEqualTo(2);
        verify(outbox).dispatchGenerationInTx(entity.id(), 0, 2, NOW.plusSeconds(5));
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
    }

    @Test
    void timeoutPrefersCommittedStreamReceiptAndDoesNotAppendOrRevive() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(generations.findOverdue(any(), eq(NOW), any(Pageable.class))).thenReturn(List.of(entity));
        Instant ended = NOW.minusSeconds(2);
        when(stream.committedTerminalInTx(entity.id(), answerId))
                .thenReturn(Optional.of(new GenerationStreamPort.CommittedTerminal("COMPLETED", null, ended)));
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());

        int handled = worker.scanTimeouts(10);

        assertThat(handled).isEqualTo(1);
        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
        verify(mutations).completeInTx(entity.id(), answerId, "COMPLETED", null, ended);
    }

    @Test
    void timeoutWithoutReceiptFailsOnceAndDuplicateDeadlineIsNoOp() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline, NOW.minusSeconds(30));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(stream.committedTerminalInTx(entity.id(), answerId)).thenReturn(Optional.empty());
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());
        var payload = new GenerationPayloads.Deadline(entity.id(), deadline.toEpochMilli());

        assertThat(worker.processDeadline(payload)).isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);
        assertThat(worker.processDeadline(payload)).isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(stream).appendTerminalInTx(sessionId, answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
        verify(mutations).completeInTx(entity.id(), answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
    }

    private GenerationWorker worker(GenerationWork work) {
        return new GenerationWorker(transactions, generations, contexts, outbox, mutations, stream, work,
                clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);
    }
}
