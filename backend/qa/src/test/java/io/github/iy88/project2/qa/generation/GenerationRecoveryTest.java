package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

class GenerationRecoveryTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.providerDefaultOnly());
    private static final QaGenerationOptions.Frozen DEFAULT_FROZEN = DEFAULT_OPTIONS.frozen();
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository modelStages =
            mock(QaGenerationModelStageRepository.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final TransactionRunner transactions = java.util.function.Supplier::get;
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void recoveryScanValidatesLimitAndRequestsOnlyTheBoundedFirstPage() {
        Instant deadline = NOW.minusSeconds(1);
        QaGenerationEntity overdue = queued(deadline, NOW.minusSeconds(30));
        bind(overdue);
        when(generations.findOverdue(anyList(), eq(NOW), any(Pageable.class)))
                .thenReturn(List.of(overdue));
        when(stream.committedTerminalInTx(overdue.id(), overdue.answerVersionId()))
                .thenReturn(Optional.empty());
        GenerationWorker worker = worker();

        assertThatThrownBy(() -> worker.scanTimeouts(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> worker.scanTimeouts(1001))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(worker.scanTimeouts(2)).isEqualTo(1);

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(generations).findOverdue(
                eq(List.of(GenerationState.QUEUED, GenerationState.RUNNING)), eq(NOW),
                page.capture());
        assertThat(page.getValue()).isEqualTo(PageRequest.of(0, 2));
    }

    @Test
    void recoveryScanCountsOnlyCandidatesStillExpirableUnderLock() {
        QaGenerationEntity expired = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(expired);
        QaGenerationEntity gone = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        when(generations.findById(gone.id())).thenReturn(Optional.empty());
        QaGenerationEntity notYetDue = queued(NOW.plusSeconds(30), NOW.minusSeconds(30));
        bind(notYetDue);
        QaGenerationEntity terminal = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        assertThat(terminal.markTerminalFromStream("FAILED", "QA_FAILED", NOW.minusSeconds(1)))
                .isTrue();
        bind(terminal);
        QaGenerationEntity lockLost = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(lockLost);
        when(mutations.lockForGeneration(lockLost.sessionId(), lockLost.id(),
                lockLost.answerVersionId())).thenReturn(null);
        when(generations.findOverdue(anyList(), eq(NOW), any(Pageable.class)))
                .thenReturn(List.of(expired, gone, notYetDue, terminal, lockLost));
        when(stream.committedTerminalInTx(any(), any())).thenReturn(Optional.empty());
        GenerationWorker worker = worker();

        assertThat(worker.scanTimeouts(5)).isEqualTo(1);

        assertThat(expired.state()).isEqualTo(GenerationState.FAILED);
        assertThat(notYetDue.state()).isEqualTo(GenerationState.QUEUED);
        assertThat(terminal.state()).isEqualTo(GenerationState.FAILED);
        assertThat(lockLost.state()).isEqualTo(GenerationState.QUEUED);
        verify(stream, times(1)).appendTerminalInTx(expired.sessionId(),
                expired.answerVersionId(), "FAILED", GenerationTerminalFinalizer.TIMEOUT_CODE, NOW);
        verify(mutations, times(1)).completeInTx(expired.id(), expired.answerVersionId(),
                "FAILED", GenerationTerminalFinalizer.TIMEOUT_CODE, NOW);
        verify(mutations, never()).lockForGeneration(gone.sessionId(), gone.id(),
                gone.answerVersionId());
    }

    @Test
    void timeoutUsesCommittedTerminalReceiptStateFailureCodeAndEndedAt() {
        QaGenerationEntity entity = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(entity);
        Instant ended = NOW.minusSeconds(4);
        when(stream.committedTerminalInTx(entity.id(), entity.answerVersionId()))
                .thenReturn(Optional.of(new GenerationStreamPort.CommittedTerminal("FAILED", "QA_MODEL_TIMEOUT", ended)));
        GenerationWorker worker = worker();

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), entity.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        assertThat(entity.endedAt()).isEqualTo(ended);
        verify(mutations).completeInTx(entity.id(), entity.answerVersionId(), "FAILED",
                "QA_MODEL_TIMEOUT", ended);
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
    }

    @Test
    void timeoutCompletesFromValidCompletionCredentialWithoutAppendingAgain() {
        QaGenerationEntity entity = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(entity);
        when(stream.committedTerminalInTx(entity.id(), entity.answerVersionId()))
                .thenReturn(Optional.empty());
        when(stream.canCompleteFromReceiptInTx(entity.id(), entity.answerVersionId()))
                .thenReturn(true);
        GenerationWorker worker = worker();

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), entity.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(entity.endedAt()).isEqualTo(NOW);
        verify(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                "COMPLETED", null, NOW);
        verify(mutations).completeInTx(entity.id(), entity.answerVersionId(), "COMPLETED",
                null, NOW);
    }

    @Test
    void timeoutFallsBackToCredentialFailureWhenCompletionReceiptIsRejected() {
        QaGenerationEntity entity = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(entity);
        when(stream.committedTerminalInTx(entity.id(), entity.answerVersionId()))
                .thenReturn(Optional.empty());
        when(stream.canCompleteFromReceiptInTx(entity.id(), entity.answerVersionId()))
                .thenReturn(true);
        doAnswer(invocation -> {
            if ("COMPLETED".equals(invocation.getArgument(2))) {
                throw new GenerationStreamPort.MissingCompletionCredentialException("missing");
            }
            return null;
        }).when(stream).appendTerminalInTx(any(), any(),
                any(), any(), any());
        GenerationWorker worker = worker();

        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(entity.id(), entity.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.TIMED_OUT);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        verify(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                "FAILED", GenerationTerminalFinalizer.COMPLETION_CREDENTIAL_FAILURE, NOW);
        verify(mutations).completeInTx(entity.id(), entity.answerVersionId(), "FAILED",
                GenerationTerminalFinalizer.COMPLETION_CREDENTIAL_FAILURE, NOW);
    }

    @Test
    void invalidTaskMessagesAreSkippedOrStaleWithoutDispatchingStage() {
        GenerationWorker worker = worker();
        UUID unknown = UUID.randomUUID();
        when(generations.findById(unknown)).thenReturn(Optional.empty());
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(unknown, 0, 1, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);
        verify(mutations, never()).lockForGeneration(any(), any(), any());

        QaGenerationEntity lockLost = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        when(generations.findById(lockLost.id())).thenReturn(Optional.of(lockLost));
        when(mutations.lockForGeneration(lockLost.sessionId(), lockLost.id(),
                lockLost.answerVersionId())).thenReturn(null);
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(lockLost.id(), 0, 1, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.STALE);

        QaGenerationEntity stale = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        bind(stale);
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(stale.id(), 0, 2, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.STALE);
        assertThat(stale.state()).isEqualTo(GenerationState.QUEUED);

        QaGenerationEntity wrongStage = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        assertThat(wrongStage.advanceStage(GenerationStage.QUERY_EMBEDDING, UUID.randomUUID(),
                0, null)).isTrue();
        bind(wrongStage);
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(wrongStage.id(), 1, 1, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.STALE);

        QaGenerationEntity terminal = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        assertThat(terminal.markTerminalFromStream("COMPLETED", null, NOW.minusSeconds(1)))
                .isTrue();
        bind(terminal);
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(terminal.id(), 0, 1, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        QaGenerationEntity lockedMissing = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        when(generations.findById(lockedMissing.id())).thenReturn(Optional.of(lockedMissing));
        when(mutations.lockForGeneration(lockedMissing.sessionId(), lockedMissing.id(),
                lockedMissing.answerVersionId())).thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(generations.findLocked(lockedMissing.id(), lockedMissing.sessionId()))
                .thenReturn(Optional.empty());
        assertThat(worker.processTask(new GenerationPayloads.GenerationTask(lockedMissing.id(), 0, 1, DEFAULT_FROZEN)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        verifyNoInteractions(outbox, modelStages);
    }

    @Test
    void invalidDeadlineMessagesAreSkippedOrStaleWithoutTerminalWrites() {
        GenerationWorker worker = worker();
        assertThatThrownBy(() -> worker.processTask(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> worker.processDeadline(null))
                .isInstanceOf(NullPointerException.class);

        UUID unknown = UUID.randomUUID();
        when(generations.findById(unknown)).thenReturn(Optional.empty());
        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(unknown, NOW.toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        QaGenerationEntity lockLost = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        when(generations.findById(lockLost.id())).thenReturn(Optional.of(lockLost));
        when(mutations.lockForGeneration(lockLost.sessionId(), lockLost.id(),
                lockLost.answerVersionId())).thenReturn(null);
        when(generations.findLocked(lockLost.id(), lockLost.sessionId()))
                .thenReturn(Optional.of(lockLost));
        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(lockLost.id(), lockLost.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        QaGenerationEntity mismatched = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        bind(mismatched);
        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(mismatched.id(), mismatched.generationDeadline().toEpochMilli() + 1)))
                .isEqualTo(GenerationWorker.ProcessingOutcome.STALE);

        QaGenerationEntity early = queued(NOW.plusSeconds(30), NOW.minusSeconds(30));
        bind(early);
        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(early.id(), early.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        QaGenerationEntity terminal = queued(NOW.minusSeconds(1), NOW.minusSeconds(30));
        assertThat(terminal.markTerminalFromStream("FAILED", "QA_FAILED", NOW.minusSeconds(1)))
                .isTrue();
        bind(terminal);
        assertThat(worker.processDeadline(new GenerationPayloads.Deadline(terminal.id(), terminal.generationDeadline().toEpochMilli())))
                .isEqualTo(GenerationWorker.ProcessingOutcome.SKIPPED);

        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
        verify(stream, never()).committedTerminalInTx(any(), any());
        verify(mutations, never()).completeInTx(any(), any(), any(), any(), any());
    }

    @Test
    void repositoryDefaultTerminalEventMapsRowsAndRejectsMissingEndedAt() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class,
                Answers.CALLS_REAL_METHODS);
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();

        assertThat(repository.findTerminalStreamEvent(null, answer)).isEmpty();
        assertThat(repository.findTerminalStreamEvent(session, null)).isEmpty();
        verify(repository, never()).findTerminalStreamEventRows(any(), any());

        doReturn(null).when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer)).isEmpty();
        doReturn(List.of()).when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer)).isEmpty();

        Instant ended = NOW.minusSeconds(5);
        doReturn(rows(new Object[] {"completed", null, ended}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer))
                .contains(new QaGenerationRepository.CommittedStreamTerminal("COMPLETED", null, ended));

        doReturn(rows(new Object[] {"failed", "QA_FAILED", Timestamp.from(ended)}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer))
                .contains(new QaGenerationRepository.CommittedStreamTerminal("FAILED", "QA_FAILED", ended));

        doReturn(rows(new Object[] {"failed", 42,
                OffsetDateTime.ofInstant(ended, ZoneOffset.UTC)}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer))
                .contains(new QaGenerationRepository.CommittedStreamTerminal("FAILED", "42", ended));

        doReturn(rows(new Object[] {"completed", null, null}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer)).isEmpty();
        doReturn(rows(new Object[] {"completed", null, "not-a-time"}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer)).isEmpty();

        doReturn(rows(new Object[] {"completed", null, ended},
                new Object[] {"failed", "LATE", NOW}))
                .when(repository).findTerminalStreamEventRows(session, answer);
        assertThat(repository.findTerminalStreamEvent(session, answer))
                .contains(new QaGenerationRepository.CommittedStreamTerminal("COMPLETED", null, ended));
    }

    @Test
    void finalizerFallsBackToCredentialFailureWhenCompletedCredentialIsMissing() {
        QaGenerationEntity entity = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        doAnswer(invocation -> {
            if ("COMPLETED".equals(invocation.getArgument(2))) {
                throw new GenerationStreamPort.MissingCompletionCredentialException("missing");
            }
            return null;
        }).when(stream).appendTerminalInTx(any(), any(),
                any(), any(), any());

        GenerationTerminalFinalizer.completeInTx(entity, GenerationState.COMPLETED, null, NOW,
                stream, mutations);

        assertThat(entity.state()).isEqualTo(GenerationState.FAILED);
        assertThat(entity.endedAt()).isEqualTo(NOW);
        verify(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                "COMPLETED", null, NOW);
        verify(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                "FAILED", GenerationTerminalFinalizer.COMPLETION_CREDENTIAL_FAILURE, NOW);
        verify(mutations).completeInTx(entity.id(), entity.answerVersionId(), "FAILED",
                GenerationTerminalFinalizer.COMPLETION_CREDENTIAL_FAILURE, NOW);
    }

    @Test
    void finalizerRethrowsMissingCredentialWhenAlreadyFailing() {
        QaGenerationEntity entity = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        doThrow(new GenerationStreamPort.MissingCompletionCredentialException("missing"))
                .when(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                        "FAILED", "QA_FAILED", NOW);

        assertThatThrownBy(() -> GenerationTerminalFinalizer.completeInTx(entity,
                GenerationState.FAILED, "QA_FAILED", NOW, stream, mutations))
                .isInstanceOf(GenerationStreamPort.MissingCompletionCredentialException.class);

        assertThat(entity.terminal()).isFalse();
        verify(stream, times(1)).appendTerminalInTx(any(), any(), any(), any(), any());
        verifyNoInteractions(mutations);
    }

    @Test
    void finalizerReturnsForMatchingTerminalStateAndRejectsConflictingState() {
        QaGenerationEntity entity = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        assertThat(entity.markTerminalFromStream("FAILED", "QA_FAILED", NOW.minusSeconds(1)))
                .isTrue();

        GenerationTerminalFinalizer.completeInTx(entity, GenerationState.FAILED, "QA_FAILED",
                NOW, stream, mutations);
        assertThatThrownBy(() -> GenerationTerminalFinalizer.completeInTx(entity,
                GenerationState.COMPLETED, null, NOW, stream, mutations))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("conflicts");

        verifyNoInteractions(stream, mutations);
    }

    @Test
    void finalizerRespectsStreamTerminalizationDuringAppend() {
        QaGenerationEntity sameState = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        doAnswer(invocation -> {
            assertThat(sameState.markTerminalFromStream("FAILED", "QA_FAILED",
                    NOW.minusSeconds(1))).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(sameState.sessionId(), sameState.answerVersionId(),
                "FAILED", "QA_FAILED", NOW);

        GenerationTerminalFinalizer.completeInTx(sameState, GenerationState.FAILED, "QA_FAILED",
                NOW, stream, mutations);

        assertThat(sameState.state()).isEqualTo(GenerationState.FAILED);
        verifyNoInteractions(mutations);

        QaGenerationEntity conflicting = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        doAnswer(invocation -> {
            assertThat(conflicting.markTerminalFromStream("COMPLETED", null,
                    NOW.minusSeconds(1))).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(conflicting.sessionId(),
                conflicting.answerVersionId(), "FAILED", "QA_FAILED", NOW);

        assertThatThrownBy(() -> GenerationTerminalFinalizer.completeInTx(conflicting,
                GenerationState.FAILED, "QA_FAILED", NOW, stream, mutations))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("conflicts");
        verify(mutations, never()).completeInTx(any(), any(), any(), any(), any());
    }

    @Test
    void finalizerFailsWhenEntityTerminalCasLosesAfterStreamWrite() {
        QaGenerationEntity entity = queued(NOW.plusSeconds(60), NOW.minusSeconds(30));
        doAnswer(invocation -> {
            assertThat(entity.advanceStage(GenerationStage.QUERY_EMBEDDING, UUID.randomUUID(),
                    0, null)).isTrue();
            return null;
        }).when(stream).appendTerminalInTx(entity.sessionId(), entity.answerVersionId(),
                "FAILED", "QA_FAILED", NOW);

        assertThatThrownBy(() -> GenerationTerminalFinalizer.completeInTx(entity,
                GenerationState.FAILED, "QA_FAILED", NOW, stream, mutations))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CAS failed");

        assertThat(entity.terminal()).isFalse();
        verify(mutations).completeInTx(entity.id(), entity.answerVersionId(), "FAILED",
                "QA_FAILED", NOW);
    }

    private QaGenerationEntity queued(Instant deadline, Instant acceptedAt) {
        return QaGenerationEntity.queued(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                "hash", deadline, acceptedAt, DEFAULT_OPTIONS);
    }

    private void bind(QaGenerationEntity entity) {
        when(mutations.lockForGeneration(entity.sessionId(), entity.id(),
                entity.answerVersionId())).thenReturn(new QaPorts.LockedQa(1, 0, null));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), entity.sessionId()))
                .thenReturn(Optional.of(entity));
    }

    private static List<Object[]> rows(Object[]... rows) {
        return Arrays.asList(rows);
    }

    private GenerationWorker worker() {
        return new GenerationWorker(transactions, generations, contexts, modelStages, outbox, mutations, stream, clock, Duration.ofSeconds(10), Duration.ofSeconds(5), 3);
    }
}
