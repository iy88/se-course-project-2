package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.QaGenerationOptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaGenerationStreamCallbackTest {
    private final GenerationCompletionReceipt.Reader receipts = mock(GenerationCompletionReceipt.Reader.class);
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void lockBatchCredentialAndTerminalShareGenerationWatermark() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        QaGenerationEntity entity = QaGenerationEntity.queued(UUID.randomUUID(), session,
                UUID.randomUUID(), answer, UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                "hash", NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        assertThat(entity.startExecution(0, 1, NOW, NOW.plusSeconds(30))).isTrue();
        UUID attempt = entity.streamAttemptId();
        when(repository.findLockedById(entity.id())).thenReturn(Optional.of(entity));
        QaGenerationStreamCallback callback = new QaGenerationStreamCallback(repository, receipts);

        var lock = callback.lockStreamStateInTx(session, entity.id(), answer);
        assertThat(lock.state()).isEqualTo("RUNNING");
        assertThat(lock.streamAttemptId()).isEqualTo(attempt);
        assertThat(lock.streamProducerExecutionEpoch()).isEqualTo(1);

        callback.updateCommittedBatchInTx(entity.id(), attempt, 1, 1);
        assertThat(entity.committedBatchNo()).isEqualTo(1);
        UUID taskId = UUID.randomUUID();
        GenerationCompletionReceipt receipt = new GenerationCompletionReceipt(entity.id(), taskId, attempt, 1, 1);
        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 1))).isFalse();
        when(receipts.findCompletionReceiptByTaskId(taskId)).thenReturn(Optional.of(receipt));
        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 1))).isTrue();
        when(receipts.findLatestCompletionReceipt(entity.id())).thenReturn(Optional.of(receipt));
        assertThatThrownBy(() -> callback.updateCommittedBatchInTx(entity.id(), attempt, 1, 2))
                .isInstanceOf(StreamException.class);
        callback.markTerminalInTx(entity.id(), answer, "COMPLETED", null, NOW.plusSeconds(2));
        assertThat(entity.state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(entity.endedAt()).isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    void activeStreamOutlivesIntakeDeadlineButDuplicateBatchesAndLateProgressCannotReviveIt() {
        var repository = mock(QaGenerationRepository.class);
        var original = NOW.plusSeconds(180);
        var entity = QaGenerationEntity.queued(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                "hash", original, NOW, QaGenerationOptions.resolve(null, QaGenerationOptions.Policy.dashScopeVerified()));
        assertThat(entity.startExecution(0, 1, NOW, original)).isTrue();
        when(repository.findLockedById(entity.id())).thenReturn(Optional.of(entity));
        for (int i = 1; i <= 8; i++) {
            var clock = Clock.fixed(NOW.plusSeconds(75L * i), ZoneOffset.UTC);
            var callback = new QaGenerationStreamCallback(repository, receipts, clock);
            callback.updateCommittedBatchInTx(entity.id(), entity.streamAttemptId(), 1, i);
            assertThat(entity.generationDeadline()).isEqualTo(clock.instant().plusSeconds(180));
            assertThat(entity.executionDeadline()).isEqualTo(entity.generationDeadline());
            assertThat(entity.intakeDeadline()).isEqualTo(original);
        }
        var last = entity.generationDeadline();
        var replay = new QaGenerationStreamCallback(repository, receipts,
                Clock.fixed(last.minusSeconds(1), ZoneOffset.UTC));
        replay.updateCommittedBatchInTx(entity.id(), entity.streamAttemptId(), 1, 8);
        entity.progress(last.plusSeconds(1));
        assertThat(entity.generationDeadline()).isEqualTo(last);
    }

    @Test
    void staleAttemptOrGapIsRejected() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        QaGenerationEntity entity = QaGenerationEntity.queued(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT,
                UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        entity.startExecution(0, 1, NOW, NOW.plusSeconds(30));
        when(repository.findLockedById(entity.id())).thenReturn(Optional.of(entity));
        QaGenerationStreamCallback callback = new QaGenerationStreamCallback(repository, receipts);

        assertThatThrownBy(() -> callback.updateCommittedBatchInTx(entity.id(), UUID.randomUUID(), 1, 1))
                .isInstanceOf(StreamException.class);
        assertThatThrownBy(() -> callback.updateCommittedBatchInTx(entity.id(),
                entity.streamAttemptId(), 1, 2))
                .isInstanceOf(StreamException.class);
    }

    @Test
    void completionCredentialRequiresMatchingImmutableReceipt() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        QaGenerationEntity entity = QaGenerationEntity.queued(UUID.randomUUID(), session,
                UUID.randomUUID(), answer, UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                "hash", NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        entity.startExecution(0, 1, NOW, NOW.plusSeconds(30));
        UUID attempt = entity.streamAttemptId();
        when(repository.findLockedById(entity.id())).thenReturn(Optional.of(entity));
        when(receipts.findLatestCompletionReceipt(entity.id())).thenReturn(Optional.empty());
        QaGenerationStreamCallback callback = new QaGenerationStreamCallback(repository, receipts);
        UUID taskId = UUID.randomUUID();

        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 0))).isFalse();

        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 1))).isFalse();
        when(receipts.findCompletionReceiptByTaskId(taskId)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), taskId, attempt, 1, 1)));
        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 0))).isFalse();
        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 1))).isFalse();
        when(receipts.findCompletionReceiptByTaskId(taskId)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), taskId, attempt, 1, 0)));
        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(entity.id(), answer, taskId, attempt, 1, 0))).isTrue();
    }

    @Test
    void finalCredentialRejectsMissingGeneration() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        UUID generationId = UUID.randomUUID();
        when(repository.findLockedById(generationId)).thenReturn(Optional.empty());
        QaGenerationStreamCallback callback = new QaGenerationStreamCallback(repository, receipts);

        assertThat(callback.verifyFinalCredentialInTx(new StreamTerminalCredential(generationId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, 0))).isFalse();
    }
}
