package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StreamWriterTerminalAdapterTest {
    private final GenerationCompletionReceipt.Reader receipts = mock(GenerationCompletionReceipt.Reader.class);
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());
    private final StreamWriter writer = mock(StreamWriter.class);
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final QaPorts.ContentReader content = mock(QaPorts.ContentReader.class);
    private final QaPorts.UsageProjection usage = mock(QaPorts.UsageProjection.class);
    private final QaPorts.ContextMeter contextMeter = mock(QaPorts.ContextMeter.class);
    private final UUID session = UUID.randomUUID();
    private final UUID answer = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private QaGenerationEntity entity;
    private StreamWriterTerminalAdapter adapter;

    @BeforeEach
    void setUp() {
        entity = QaGenerationEntity.queued(UUID.randomUUID(), session, UUID.randomUUID(), answer,
                UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW,
                DEFAULT_OPTIONS);
        entity.startExecution(0, 1, NOW, NOW.plusSeconds(30));
        entity.advanceStage(GenerationStage.GENERATE, task, 0, null);
        when(generations.findByAnswerVersionId(answer)).thenReturn(Optional.of(entity));
        when(generations.findLocked(entity.id(), session)).thenReturn(Optional.of(entity));
        when(generations.findById(entity.id())).thenReturn(Optional.of(entity));
        when(mutations.lockForGeneration(session, entity.id(), answer))
                .thenReturn(new QaPorts.LockedQa(7, 0, null));
        when(content.citationsByAnswer(answer)).thenReturn(List.of());
        when(usage.readAnswerUsage(answer)).thenReturn(QaViews.QueryTokenUsage.unknown());
        adapter = new StreamWriterTerminalAdapter(writer, generations, mutations, content, usage, receipts,
                contextMeter, mock(QaPorts.LlmTracePort.class));
        when(generations.hasRecordedOutput(entity.id(), task, answer, false)).thenReturn(true);
        when(contextMeter.measure(any(), any(), any(), any())).thenReturn(QaViews.ContextUsage.unavailable());
    }

    @Test
    void terminalContextUsageUsesEffectiveBranchAndExcludesFailedAnswer() {
        QaViews.ContextUsage completedUsage =
                new QaViews.ContextUsage(120L, 1000L, 800L, 680L, 200L, "EXACT");
        when(contextMeter.measure(org.mockito.ArgumentMatchers.eq(session),
                org.mockito.ArgumentMatchers.eq(List.of(QaPorts.MessageRef.assistant(answer))),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.eq(List.of())))
                .thenReturn(completedUsage);
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, entity.streamAttemptId(), 1, 0)));

        adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW);

        ArgumentCaptor<StreamEvents.Terminal> terminal = ArgumentCaptor.forClass(StreamEvents.Terminal.class);
        verify(writer).terminal(any(), terminal.capture(), any());
        assertThat(terminal.getValue().contextUsage()).isEqualTo(completedUsage);
    }

    @Test
    void failedTerminalContextUsageDoesNotIncludeTheFailedAnswer() {
        when(usage.readAnswerUsage(answer)).thenReturn(
                new QaViews.QueryTokenUsage(null, null, null, "PENDING", "PENDING", "PENDING"));

        adapter.appendTerminalInTx(session, answer, "FAILED", "PROVIDER_FAILED", NOW);

        ArgumentCaptor<StreamEvents.Terminal> terminal = ArgumentCaptor.forClass(StreamEvents.Terminal.class);
        verify(writer).terminal(any(), terminal.capture(), any());
        assertThat(terminal.getValue().contextUsage()).isEqualTo(QaViews.ContextUsage.unavailable());
        assertThat(terminal.getValue().queryTokenUsage()).isEqualTo(QaViews.QueryTokenUsage.unknown());
    }

    @Test
    void completionUsesImmutableReceiptAndWritesTerminalOnce() {
        UUID attempt = entity.streamAttemptId();
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, attempt, 1, 0)));

        adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW);

        ArgumentCaptor<StreamBatchCredentials> credentials = ArgumentCaptor.forClass(StreamBatchCredentials.class);
        ArgumentCaptor<StreamEvents.Terminal> terminal = ArgumentCaptor.forClass(StreamEvents.Terminal.class);
        ArgumentCaptor<StreamTerminalCredential> credential = ArgumentCaptor.forClass(StreamTerminalCredential.class);
        verify(writer).terminal(credentials.capture(), terminal.capture(), credential.capture());
        assertThat(credentials.getValue().attemptId()).isEqualTo(attempt);
        assertThat(credentials.getValue().producerExecutionEpoch()).isEqualTo(1);
        assertThat(credential.getValue().taskId()).isEqualTo(task);
        assertThat(credential.getValue().finalBatchNo()).isZero();
        assertThat(terminal.getValue().state()).isEqualTo("COMPLETED");
        assertThat(terminal.getValue().historyRevision()).isEqualTo("7");
        assertThat(terminal.getValue().queryTokenUsage()).isEqualTo(QaViews.QueryTokenUsage.unknown());
    }

    @Test
    void receiptWithoutRecordedOutputCannotCompleteNormallyOrDuringRecovery() {
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, entity.streamAttemptId(), 1, 0)));
        when(generations.hasRecordedOutput(entity.id(), task, answer, false)).thenReturn(false);
        assertThat(adapter.canCompleteFromReceiptInTx(entity.id(), answer)).isFalse();
        assertThatThrownBy(() -> adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW))
                .isInstanceOf(GenerationStreamPort.MissingCompletionCredentialException.class);
        verify(writer, org.mockito.Mockito.never()).terminal(any(), any(), any());
        when(generations.findTerminalStreamEvent(session, answer)).thenReturn(Optional.of(
                new QaGenerationRepository.CommittedStreamTerminal("COMPLETED", null, NOW)));
        assertThat(adapter.committedTerminalInTx(entity.id(), answer)).contains(
                new GenerationStreamPort.CommittedTerminal("FAILED", "QA_OUTPUT_RECORD_FAILED", NOW));
    }

    @Test
    void usageReadFailureDoesNotProduceSuccess() {
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, entity.streamAttemptId(), 1, 0)));
        when(usage.readAnswerUsage(answer)).thenThrow(new IllegalStateException("store failure"));
        assertThatThrownBy(() -> adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW))
                .isInstanceOf(IllegalStateException.class).hasMessage("store failure");
        verify(writer, org.mockito.Mockito.never()).terminal(any(), any(), any());
    }

    @Test
    void completionRejectsMissingOrWatermarkMismatchedReceiptInsteadOfGuessing() {
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW))
                .isInstanceOf(GenerationStreamPort.MissingCompletionCredentialException.class);

        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, entity.streamAttemptId(), 1, 5)));
        assertThatThrownBy(() -> adapter.appendTerminalInTx(session, answer, "COMPLETED", null, NOW))
                .isInstanceOf(GenerationStreamPort.MissingCompletionCredentialException.class);
        verify(writer, org.mockito.Mockito.never()).terminal(any(), any(), any());
    }

    @Test
    void failureOnQueuedGenerationBindsAFailureAttemptBeforeWritingTerminal() {
        QaGenerationEntity queued = QaGenerationEntity.queued(UUID.randomUUID(), session, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash",
                NOW.minusSeconds(1), NOW.minusSeconds(30), DEFAULT_OPTIONS);
        when(usage.readAnswerUsage(queued.answerVersionId())).thenReturn(QaViews.QueryTokenUsage.unknown());
        when(generations.findByAnswerVersionId(queued.answerVersionId())).thenReturn(Optional.of(queued));
        when(generations.findLocked(queued.id(), session)).thenReturn(Optional.of(queued));
        when(mutations.lockForGeneration(session, queued.id(), queued.answerVersionId()))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));

        adapter.appendTerminalInTx(session, queued.answerVersionId(), "FAILED", "QA_GENERATION_TIMEOUT", NOW);

        assertThat(queued.streamAttemptId()).isNotNull();
        assertThat(queued.streamProducerExecutionEpoch()).isEqualTo(1);
        ArgumentCaptor<StreamEvents.Terminal> terminal = ArgumentCaptor.forClass(StreamEvents.Terminal.class);
        verify(writer).terminal(any(), terminal.capture(), any());
        assertThat(terminal.getValue().state()).isEqualTo("FAILED");
        assertThat(terminal.getValue().code()).isEqualTo("QA_GENERATION_TIMEOUT");
    }

    @Test
    void timeoutReceiptCheckAndCommittedTerminalRespectIdentity() {
        UUID attempt = entity.streamAttemptId();
        when(receipts.findCompletionReceiptByTaskId(task)).thenReturn(Optional.of(
                new GenerationCompletionReceipt(entity.id(), task, attempt, 1, 0)));
        assertThat(adapter.canCompleteFromReceiptInTx(entity.id(), answer)).isTrue();
        assertThat(adapter.canCompleteFromReceiptInTx(entity.id(), UUID.randomUUID())).isFalse();

        Instant ended = NOW.minusSeconds(2);
        when(generations.findTerminalStreamEvent(session, answer)).thenReturn(Optional.of(
                new QaGenerationRepository.CommittedStreamTerminal("FAILED", "MODEL_FAILURE", ended)));
        assertThat(adapter.committedTerminalInTx(entity.id(), answer)).contains(
                new GenerationStreamPort.CommittedTerminal("FAILED", "MODEL_FAILURE", ended));
    }
}
