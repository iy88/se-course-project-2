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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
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
    private final UUID partId = UUID.randomUUID();
    private QaPorts.QaMutationPort mutation;
    private StreamRepository repository;
    private FakeGeneration generation;
    private FakeEvents events;
    private JpaStreamWriter writer;

    @BeforeEach
    void setUp() {
        mutation = mock(QaPorts.QaMutationPort.class);
        repository = mock(StreamRepository.class);
        generation = new FakeGeneration();
        events = new FakeEvents();
        when(repository.findBatchHash(any(), any(), anyLong())).thenReturn(Optional.empty());
        when(repository.findTerminalEntity(any(), any())).thenReturn(Optional.empty());
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        writer = new JpaStreamWriter(mutation, generation, events, repository, DIRECT, clock);
    }

    @Test
    void commitsSourcesDeltaAndTerminalWithStableWatermarks() {
        StreamBatchCredentials sources = credentials(1, "hash-1");
        var sourcesResult = writer.sources(sources, new StreamEvents.Sources(answerId, false,
                List.of(), List.of(), List.of()));
        assertThat(sourcesResult).isEqualTo(new StreamWriter.WriteResult(1, 1, 1, false));
        assertThat(generation.committedBatchNo).isEqualTo(1);
        assertThat(events.types).containsExactly(StreamEvents.SOURCES);

        StreamBatchCredentials delta = credentials(2, "hash-2");
        var deltaResult = writer.delta(delta, new StreamEvents.Delta(answerId, partId, "GENERAL",
                "hello", List.of()));
        assertThat(deltaResult).isEqualTo(new StreamWriter.WriteResult(2, 2, 2, false));
        verify(repository).appendPartDelta(answerId, partId, "GENERAL", "hello");
        assertThat(generation.deltaCount).isOne();
        assertThat(generation.committedBatchNo).isEqualTo(2);
        assertThat(events.types).containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA);

        // Replaying the same batch no-ops; changing its hash conflicts.
        when(repository.findBatchHash(generationId, attemptId, 2)).thenReturn(Optional.of("hash-2"));
        var replay = writer.delta(delta, new StreamEvents.Delta(answerId, partId, "GENERAL",
                "hello", List.of()));
        assertThat(replay.duplicate()).isTrue();
        assertThat(events.types).hasSize(2);
        assertThatThrownBy(() -> writer.delta(credentials(2, "changed"), new StreamEvents.Delta(answerId,
                partId, "GENERAL", "hello", List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.BATCH_CONFLICT));

        // A gap is rejected without consuming a sequence or event.
        assertThatThrownBy(() -> writer.delta(credentials(4, "hash-4"), new StreamEvents.Delta(answerId,
                partId, "GENERAL", "gap", List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.BATCH_GAP));
        assertThat(events.types).hasSize(2);

        var terminal = StreamEvents.Terminal.completed(answerId, "3", List.of(),
                io.github.iy88.project2.qa.QaViews.QueryTokenUsage.unknown(),
                io.github.iy88.project2.qa.QaViews.ContextUsage.unavailable());
        var terminalCredential = new StreamTerminalCredential(generationId, answerId, UUID.randomUUID(),
                attemptId, 1, 2);
        var terminalResult = writer.terminal(credentials(3, "terminal-hash"), terminal, terminalCredential);
        assertThat(terminalResult).isEqualTo(new StreamWriter.WriteResult(3, 3, 2, false));
        assertThat(generation.terminalState).isEqualTo("COMPLETED");
        assertThat(events.types).containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA,
                StreamEvents.COMPLETED);
        verify(mutation).completeInTx(eq(generationId), eq(answerId), eq("COMPLETED"), isNull(), eq(NOW));

        // A repeated terminal from the committed stream is a duplicate no-op.
        StreamEventEntity existing = new StreamEventEntity(sessionId, 3, StreamEvents.COMPLETED,
                answerId, "{}", NOW);
        when(repository.findTerminalEntity(sessionId, answerId)).thenReturn(Optional.of(existing));
        var repeated = writer.terminal(credentials(3, "terminal-hash"), terminal, terminalCredential);
        assertThat(repeated).isEqualTo(new StreamWriter.WriteResult(3, 3, 2, true));
        assertThat(events.types).hasSize(3);
    }

    @Test
    void rejectsStaleEpochExpiredDeadlineAndMismatchedCompletionCredential() {
        generation.attemptId = UUID.randomUUID();
        assertThatThrownBy(() -> writer.sources(credentials(1, "hash-1"),
                new StreamEvents.Sources(answerId, false, List.of(), List.of(), List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.STALE_GENERATION));

        generation.attemptId = attemptId;
        generation.deadline = NOW.minusSeconds(1);
        assertThatThrownBy(() -> writer.sources(credentials(1, "hash-1"),
                new StreamEvents.Sources(answerId, false, List.of(), List.of(), List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThat(events.types).isEmpty();

        generation.deadline = NOW.plusSeconds(30);
        StreamEvents.Terminal terminal = StreamEvents.Terminal.completed(answerId, "1", List.of(),
                io.github.iy88.project2.qa.QaViews.QueryTokenUsage.unknown(),
                io.github.iy88.project2.qa.QaViews.ContextUsage.unavailable());
        StreamTerminalCredential wrongBatch = new StreamTerminalCredential(generationId, answerId,
                UUID.randomUUID(), attemptId, 1, 5);
        assertThatThrownBy(() -> writer.terminal(credentials(1, "h"), terminal, wrongBatch))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        generation.credentialAccepted = false;
        StreamTerminalCredential credential = new StreamTerminalCredential(generationId, answerId,
                UUID.randomUUID(), attemptId, 1, 0);
        assertThatThrownBy(() -> writer.terminal(credentials(1, "h"), terminal, credential))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        verify(mutation, never()).completeInTx(any(), any(), any(), any(), any());
    }

    @Test
    void persistsCitedMetadataBeforeLinkingAndPreservesCitationOrder() {
        UUID citationOne = UUID.randomUUID();
        UUID citationTwo = UUID.randomUUID();
        var viewOne = new QaViews.CitationView(citationOne, answerId, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "A", "a.pdf", null,
                List.of(new QaViews.LocatorView("p=1", 0, 2)), "AVAILABLE");
        var viewTwo = new QaViews.CitationView(citationTwo, answerId, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "B", "b.pdf", null, List.of(), "AVAILABLE");
        StreamEvents.Delta delta = new StreamEvents.Delta(answerId, partId, "MATERIAL", "正文",
                List.of(citationTwo, citationOne));

        var result = writer.delta(credentials(1, "hash-cited"), delta, List.of(viewOne, viewTwo));

        assertThat(result).isEqualTo(new StreamWriter.WriteResult(1, 1, 1, false));
        InOrder order = Mockito.inOrder(repository);
        order.verify(repository).appendPartDelta(answerId, partId, "MATERIAL", "正文");
        order.verify(repository).persistCitations(answerId, List.of(viewOne, viewTwo));
        order.verify(repository).linkCitations(delta);
        assertThat(generation.deltaCount).isOne();
        assertThat(events.types).containsExactly(StreamEvents.DELTA);

        writer.delta(credentials(2, "hash-legacy"), new StreamEvents.Delta(answerId, partId,
                "MATERIAL", "更多", List.of()), null);
        verify(repository, Mockito.times(1)).persistCitations(eq(answerId), any());
        assertThatThrownBy(() -> writer.delta(credentials(3, "hash-forged"),
                new StreamEvents.Delta(answerId, partId, "MATERIAL", "伪造",
                        List.of(citationOne)), List.of(viewTwo)))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));
    }

    private StreamBatchCredentials credentials(long batchNo, String hash) {
        return new StreamBatchCredentials(generationId, sessionId, answerId, attemptId, 1, batchNo, hash);
    }

    private final class FakeGeneration implements GenerationStreamCallback {
        UUID attemptId = JpaStreamWriterTest.this.attemptId;
        Instant deadline = NOW.plusSeconds(30);
        long committedBatchNo;
        String state = "RUNNING";
        int deltaCount;
        boolean credentialAccepted = true;
        String terminalState;

        @Override
        public GenerationStreamLock lockStreamStateInTx(UUID sessionId, UUID generationId,
                UUID answerVersionId) {
            return new GenerationStreamLock(generationId, sessionId, answerVersionId, state, attemptId,
                    1, committedBatchNo, deadline);
        }

        @Override
        public void appendDeltaInTx(UUID answerVersionId, StreamEvents.Delta delta) {
            deltaCount++;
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
        long seq;

        @Override
        public long appendInTx(UUID sessionId, UUID answerVersionId, String eventType, Object payload) {
            types.add(eventType);
            return ++seq;
        }
    }
}
