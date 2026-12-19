package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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

class GenerationWorkerTerminalTest {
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
    void realStreamTerminalDoesNotCallCompleteInTxTwice() {
        doAnswer(invocation -> {
            mutations.completeInTx(entity.id(), answerId, "COMPLETED", null, NOW);
            assertThat(entity.markTerminalFromStream("COMPLETED", null, NOW)).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());

        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);

        verify(mutations, times(1)).completeInTx(entity.id(), answerId, "COMPLETED", null, NOW);
        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
    }

    @Test
    void completedWorkWithoutImmutableReceiptFailsClosedAndPreservesStream() {
        doAnswer(invocation -> {
            throw new GenerationStreamPort.MissingCompletionCredentialException("missing receipt");
        }).when(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());

        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(entity.id(), 0, 1)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.PROCESSED);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(stream).appendTerminalInTx(eq(sessionId), eq(answerId), eq("FAILED"),
                eq("QA_COMPLETION_CREDENTIAL_INVALID"), eq(NOW));
        verify(mutations).completeInTx(entity.id(), answerId, "FAILED",
                "QA_COMPLETION_CREDENTIAL_INVALID", NOW);
    }

    @Test
    void timeoutChecksImmutableReceiptBeforeFailing() {
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(entity.id(), sessionId, entity.questionVersionId(), answerId,
                entity.actorId(), entity.accessLevel(), entity.requestId(), "hash", deadline,
                NOW.minusSeconds(30));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(stream.committedTerminalInTx(entity.id(), answerId)).thenReturn(Optional.empty());
        when(stream.canCompleteFromReceiptInTx(entity.id(), answerId)).thenReturn(true);
        doAnswer(invocation -> {
            assertThat(entity.markTerminalFromStream("COMPLETED", null, NOW)).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        GenerationWorker worker = worker(context -> GenerationWorkResult.completed());

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), deadline.toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
        verify(stream).appendTerminalInTx(sessionId, answerId, "COMPLETED", null, NOW);
        verify(mutations, times(0)).completeInTx(any(), any(), any(), any(), any());
    }

    private GenerationWorker worker(GenerationWork work) {
        return new GenerationWorker(transactions, generations, contexts, outbox, mutations, stream, work,
                clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);
    }
}
