package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.TransactionStatus;

class JpaStreamWriterTest {
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");
    private static final TransactionOperations DIRECT = new TransactionOperations() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }
    };

    private final UUID generationId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final UUID answerId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private QaPorts.QaMutationPort mutation;
    private StreamRepository repository;
    private FakeGeneration generation;
    private FakeEvents events;
    private FakeOutput output;
    private JpaStreamWriter writer;

    @BeforeEach
    void setUp() {
        mutation = mock(QaPorts.QaMutationPort.class);
        repository = mock(StreamRepository.class);
        generation = new FakeGeneration();
        events = new FakeEvents();
        output = new FakeOutput();
        when(repository.findBatchHash(any(), any(), anyLong())).thenReturn(Optional.empty());
        when(repository.findTerminalEntity(any(), any())).thenReturn(Optional.empty());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        writer = new JpaStreamWriter(mutation, generation, events, repository, DIRECT, clock, output);
    }

    @Test
    void commitsRawSourcesDeltaAndTerminalWithStableWatermarks() {
        StreamBatchCredentials sources = credentials(1, "hash-1");
        var sourcesPayload = new StreamEvents.Sources(answerId, true, List.of(), List.of(), List.of(new QaViews.CitationView(UUID.randomUUID(), answerId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "Title", "file.pdf", null, List.of(), "AVAILABLE", 1)), List.of());
        var sourcesResult = writer.sources(sources, sourcesPayload);
        assertThat(sourcesResult).isEqualTo(new StreamWriter.WriteResult(1, 1, 1, false));
        verify(repository).persistSources(sourcesPayload);
        assertThat(generation.committedBatchNo).isEqualTo(1);
        assertThat(events.types).containsExactly(StreamEvents.SOURCES);

        StreamBatchCredentials delta = credentials(2, "hash-2");
        var deltaPayload = new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "hello\r\n");
        var deltaResult = writer.delta(delta, deltaPayload);
        assertThat(deltaResult).isEqualTo(new StreamWriter.WriteResult(2, 2, 2, false));
        assertThat(output.opened).containsExactly(answerId);
        assertThat(output.appended).containsExactly(answerId + ":CONTENT:hello\r\n");
        assertThat(output.openCalls).isOne();
        assertThat(generation.committedBatchNo).isEqualTo(2);
        assertThat(events.types).containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA);
        assertThat(events.lastDelta.channel()).isEqualTo(StreamEvents.CHANNEL_CONTENT);
        assertThat(events.lastDelta.textAppend()).isEqualTo("hello\r\n");

        // Replaying the same batch no-ops; changing its hash conflicts.
        when(repository.findBatchHash(generationId, attemptId, 2)).thenReturn(Optional.of("hash-2"));
        var replay = writer.delta(delta, new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "hello\r\n"));
        assertThat(replay.duplicate()).isTrue();
        assertThat(output.appended).hasSize(1);
        assertThat(events.types).hasSize(2);
        assertThatThrownBy(() -> writer.delta(credentials(2, "changed"), new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "hello\r\n")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.BATCH_CONFLICT));

        // A gap is rejected without consuming a sequence or event.
        assertThatThrownBy(() -> writer.delta(credentials(4, "hash-4"), new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "gap")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.BATCH_GAP));
        assertThat(events.types).hasSize(2);

        var terminal = StreamEvents.Terminal.completed(answerId, List.of(),
                QaViews.QueryTokenUsage.unknown(), QaViews.ContextUsage.unavailable());
        when(mutation.completeInTx(generationId, answerId, "COMPLETED", null, NOW)).thenReturn(4L);
        var terminalCredential = new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(), attemptId, 1, 2);
        var terminalResult = writer.terminal(credentials(3, "terminal-hash"), terminal, terminalCredential);
        assertThat(terminalResult).isEqualTo(new StreamWriter.WriteResult(3, 3, 2, false));
        assertThat(generation.terminalState).isEqualTo("COMPLETED");
        assertThat(output.sealed).containsExactly(answerId + ":COMPLETED");
        assertThat(output.rows.get(answerId).content).isEqualTo("hello\r\n");
        assertThat(output.rows.get(answerId).thinking).isNull();
        assertThat(events.types).containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA,
                StreamEvents.COMPLETED);
        assertThat(events.lastTerminal.historyRevision()).isEqualTo("4");
        verify(mutation).completeInTx(eq(generationId), eq(answerId), eq("COMPLETED"), isNull(), eq(NOW));

        // A repeated terminal from the committed stream is a duplicate no-op.
        StreamEventEntity existing = new StreamEventEntity(sessionId, 3, StreamEvents.COMPLETED, answerId, "{}", NOW);
        when(repository.findTerminalEntity(sessionId, answerId)).thenReturn(Optional.of(existing));
        var repeated = writer.terminal(credentials(3, "terminal-hash"), terminal, terminalCredential);
        assertThat(repeated).isEqualTo(new StreamWriter.WriteResult(3, 3, 2, true));
        assertThat(output.sealed).hasSize(1);
        assertThat(events.types).hasSize(3);
    }

    @Test
    void terminalSealsFailurePrefixWithoutOverwritingCommittedChannels() {
        writer.delta(credentials(1, "hash-think"), new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_THINKING, "思考前缀"));
        writer.delta(credentials(2, "hash-content"), new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "半行正文"));

        var failed = StreamEvents.Terminal.failed(answerId, List.of(),
                QaViews.QueryTokenUsage.unknown(), QaViews.ContextUsage.unavailable(),
                "QA_GENERATION_FAILED", "生成失败", false);
        when(mutation.completeInTx(generationId, answerId, "FAILED", "QA_GENERATION_FAILED", NOW))
                .thenReturn(3L);
        var result = writer.terminal(credentials(3, "failed-hash"), failed,
                new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(), attemptId, 1, 2));

        assertThat(result.committedBatchNo()).isEqualTo(2);
        assertThat(output.rows.get(answerId).thinking).isEqualTo("思考前缀");
        assertThat(output.rows.get(answerId).content).isEqualTo("半行正文");
        assertThat(output.sealed).containsExactly(answerId + ":FAILED");
        assertThat(generation.terminalState).isEqualTo("FAILED");
        assertThat(events.lastTerminal.historyRevision()).isEqualTo("3");
        assertThat(events.lastTerminal.code()).isEqualTo("QA_GENERATION_FAILED");
        assertThatThrownBy(() -> writer.delta(credentials(3, "late-after-failure"),
                new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_THINKING, "late")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThat(output.appended).hasSize(2);
    }

    @Test
    void failureWithoutCommittedOutputDoesNotCreateOrBindAnOutputMessage() {
        var failed = StreamEvents.Terminal.failed(answerId, List.of(),
                QaViews.QueryTokenUsage.unknown(), QaViews.ContextUsage.unavailable(),
                "QA_GENERATION_FAILED", "生成失败", false);
        writer.terminal(credentials(1, "failed-empty-hash"), failed,
                new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(), attemptId, 1, 0));

        assertThat(output.openCalls).isZero();
        assertThat(output.appended).isEmpty();
        assertThat(output.rows).isEmpty();
        assertThat(output.sealed).containsExactly(answerId + ":FAILED");
    }

    @Test
    void rejectsStaleEpochExpiredDeadlineAndMismatchedCompletionCredential() {
        generation.attemptId = UUID.randomUUID();
        assertThatThrownBy(() -> writer.sources(credentials(1, "hash-1"),
                new StreamEvents.Sources(answerId, false, List.of(), List.of(), List.of(), List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.STALE_GENERATION));

        generation.attemptId = attemptId;
        generation.deadline = NOW.minusSeconds(1);
        assertThatThrownBy(() -> writer.sources(credentials(1, "hash-1"),
                new StreamEvents.Sources(answerId, false, List.of(), List.of(), List.of(), List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThat(events.types).isEmpty();

        generation.deadline = NOW.plusSeconds(30);
        StreamEvents.Terminal terminal = StreamEvents.Terminal.completed(answerId, List.of(),
                QaViews.QueryTokenUsage.unknown(), QaViews.ContextUsage.unavailable());
        StreamTerminalCredential wrongBatch = new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(), attemptId, 1, 5);
        assertThatThrownBy(() -> writer.terminal(credentials(1, "h"), terminal, wrongBatch))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        generation.credentialAccepted = false;
        StreamTerminalCredential credential = new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(), attemptId, 1, 0);
        assertThatThrownBy(() -> writer.terminal(credentials(1, "h"), terminal, credential))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        verify(mutation, never()).completeInTx(any(), any(), any(), any(), any());
    }

    @Test
    void rejectsInvalidChannelEmptyAppendAndOutputIdentityConflict() {
        assertThatThrownBy(() -> writer.delta(credentials(1, "empty"),
                new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThat(output.openCalls).isZero();

        output.forcedMessageId = UUID.randomUUID();
        assertThatThrownBy(() -> writer.delta(credentials(1, "wrong-id"),
                new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "text")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThat(output.appended).isEmpty();
        assertThat(events.types).isEmpty();
    }

    private StreamBatchCredentials credentials(long batchNo, String hash) {
        return new StreamBatchCredentials(generationId, sessionId, answerId, attemptId, 1, batchNo, hash);
    }

    private final class FakeGeneration implements GenerationStreamCallback {
        UUID attemptId = JpaStreamWriterTest.this.attemptId;
        Instant deadline = NOW.plusSeconds(30);
        long committedBatchNo;
        String state = "RUNNING";
        boolean credentialAccepted = true;
        String terminalState;

        @Override
        public GenerationStreamLock lockStreamStateInTx(UUID sessionId, UUID generationId,
                UUID answerVersionId) {
            return new GenerationStreamLock(generationId, sessionId, answerVersionId, state,
                    attemptId, 1, committedBatchNo, deadline);
        }

        @Override
        public void updateCommittedBatchInTx(UUID generationId, UUID attemptId, long producerExecutionEpoch,
                long batchNo) {
            committedBatchNo = batchNo;
        }

        @Override
        public boolean verifyFinalCredentialInTx(StreamTerminalCredential credential) {
            return credentialAccepted;
        }

        @Override
        public void markTerminalInTx(UUID generationId, UUID answerVersionId, String terminalState,
                String failureCode, Instant endedAt) {
            this.terminalState = terminalState;
            this.state = terminalState;
        }
    }

    private static final class FakeEvents implements QaPorts.QaEventPort {
        final List<String> types = new ArrayList<>();
        StreamEvents.Delta lastDelta;
        StreamEvents.Terminal lastTerminal;
        long seq;

        @Override
        public long appendInTx(UUID sessionId, UUID answerVersionId, String eventType, Object payload) {
            types.add(eventType);
            if (payload instanceof StreamEvents.Delta delta) {
                lastDelta = delta;
            } else if (payload instanceof StreamEvents.Terminal terminal) {
                lastTerminal = terminal;
            }
            return ++seq;
        }
    }

    private static final class FakeOutput implements QaPorts.OutputMessageStore {
        final List<UUID> opened = new ArrayList<>();
        final List<String> appended = new ArrayList<>();
        final List<String> sealed = new ArrayList<>();
        final Map<UUID, Row> rows = new LinkedHashMap<>();
        UUID forcedMessageId;
        int openCalls;

        @Override
        public UUID openOutputMessageInTx(UUID answerVersionId) {
            openCalls++;
            UUID id = forcedMessageId != null ? forcedMessageId : answerVersionId;
            if (forcedMessageId == null) {
                opened.add(id);
                rows.computeIfAbsent(id, ignored -> new Row());
            }
            return id;
        }

        @Override
        public void appendChannelInTx(UUID messageId, String channel, String textAppend) {
            appended.add(messageId + ":" + channel + ":" + textAppend);
            Row row = rows.computeIfAbsent(messageId, ignored -> new Row());
            if (StreamEvents.CHANNEL_CONTENT.equals(channel)) {
                row.content += textAppend;
            } else {
                row.thinking = (row.thinking == null ? "" : row.thinking) + textAppend;
            }
        }

        @Override
        public void sealOutputMessageInTx(UUID messageId, String terminalState) {
            sealed.add(messageId + ":" + terminalState);
            Row row = rows.get(messageId);
            if (row != null) {
                row.status = terminalState;
            }
        }
    }

    private static final class Row {
        String content = "";
        String thinking;
        String status = "PREPARING";
    }
}
