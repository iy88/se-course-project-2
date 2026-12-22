package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;

import static org.assertj.core.api.Assertions.assertThat;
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
        Instant deadline = NOW.minusSeconds(1);
        entity = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, UUID.randomUUID(), answerId,
                UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash", deadline,
                NOW.minusSeconds(30),
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        when(mutations.lockForGeneration(sessionId, entity.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), sessionId)).thenReturn(Optional.of(entity));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(entity.id())).thenReturn(List.of());
    }

    @Test
    void realStreamTerminalDoesNotCallCompleteInTxTwice() {
        doAnswer(invocation -> {
            mutations.completeInTx(entity.id(), answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
            assertThat(entity.markTerminalFromStream("FAILED", "QA_GENERATION_TIMEOUT", NOW)).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(sessionId, answerId, "FAILED", "QA_GENERATION_TIMEOUT", NOW);
        GenerationWorker worker = worker();

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), entity.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        verify(mutations, times(1)).completeInTx(entity.id(), answerId, "FAILED",
                "QA_GENERATION_TIMEOUT", NOW);
        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
    }

    @Test
    void committedReceiptCompletesOnceWithoutSecondStreamAppend() {
        Instant ended = NOW.minusSeconds(2);
        when(stream.committedTerminalInTx(entity.id(), answerId)).thenReturn(Optional.of(
                new GenerationStreamPort.CommittedTerminal("COMPLETED", null, ended)));
        GenerationWorker worker = worker();

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), entity.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        verify(stream, org.mockito.Mockito.never()).appendTerminalInTx(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
        verify(mutations).completeInTx(entity.id(), answerId, "COMPLETED", null, ended);
        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
    }

    private GenerationWorker worker() {
        return new GenerationWorker(transactions, generations, contexts, modelStages, outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);
    }
}
