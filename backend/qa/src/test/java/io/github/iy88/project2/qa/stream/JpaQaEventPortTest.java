package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class JpaQaEventPortTest {
    @Test
    void appendsEventInTransactionAndPublishesWakeOnlyAfterCommit() {
        UUID sessionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-19T00:00:00Z");
        QaPorts.QaMutationPort mutation = mock(QaPorts.QaMutationPort.class);
        StreamRepository repository = mock(StreamRepository.class);
        when(mutation.nextStreamSeqInTx(sessionId)).thenReturn(7L);
        List<String> wakes = new ArrayList<>();
        var port = new JpaQaEventPort(mutation, repository, new StreamPayloadCodec(), new AfterCommitStreamWake((id, seq) -> wakes.add(id + ":" + seq)), Clock.fixed(now, ZoneOffset.UTC));
        TransactionSynchronizationManager.initSynchronization();
        try {
            long seq = port.appendInTx(sessionId, answerId, StreamEvents.DELTA,
                    new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, "文本"));
            assertThat(seq).isEqualTo(7L);
            verify(repository).addEvent(eq(sessionId), eq(7L), eq(StreamEvents.DELTA), eq(answerId),
                    any(String.class), eq(now));
            assertThat(wakes).isEmpty();
            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }
            assertThat(wakes).containsExactly(sessionId + ":7");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void rejectsConnectionOnlyEventsAndMissingPayloads() {
        QaPorts.QaMutationPort mutation = mock(QaPorts.QaMutationPort.class);
        StreamRepository repository = mock(StreamRepository.class);
        var port = new JpaQaEventPort(mutation, repository, new StreamPayloadCodec(), new AfterCommitStreamWake((id, seq) -> { }), Clock.systemUTC());
        UUID sessionId = UUID.randomUUID();
        assertThatThrownBy(() -> port.appendInTx(sessionId, null, StreamEvents.SNAPSHOT, "{}"))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> port.appendInTx(sessionId, null, StreamEvents.PATH_CHANGED, null))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        verify(mutation, org.mockito.Mockito.never()).nextStreamSeqInTx(any());
    }

    @Test
    void contentReaderProjectsRawChannelsCitationsAndLocators() {
        UUID answerId = UUID.randomUUID();
        UUID citationId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        String content = "正文\n[cite:1]";
        String thinking = "思考";
        var em = mock(jakarta.persistence.EntityManager.class);
        var rawQuery = mock(jakarta.persistence.Query.class);
        var countQuery = mock(jakarta.persistence.Query.class);
        var sentQuery = mock(jakarta.persistence.Query.class);
        var byIdQuery = mock(jakarta.persistence.Query.class);
        var byIdsQuery = mock(jakarta.persistence.Query.class);
        List<Object[]> citationRows = List.<Object[]>of(new Object[] { citationId, answerId,
                materialId, versionId, fileId, "资料", "file.pdf", null,
                "[{\"unitRef\":\"p=1\",\"start\":0,\"end\":4}]", 0 });
        when(rawQuery.setParameter(anyInt(), any())).thenReturn(rawQuery);
        when(rawQuery.getResultList()).thenReturn(List.<Object[]>of(new Object[] { content, thinking, "COMPLETED", "COMPLETED", "sealed", answerId }));
        when(countQuery.getSingleResult()).thenReturn(1L);
        when(sentQuery.setParameter(anyInt(), any())).thenReturn(sentQuery);
        when(sentQuery.getResultList()).thenReturn(citationRows);
        when(byIdQuery.setParameter(anyInt(), any())).thenReturn(byIdQuery);
        when(byIdQuery.getResultList()).thenReturn(citationRows);
        when(byIdsQuery.setParameter(anyInt(), any())).thenReturn(byIdsQuery);
        when(byIdsQuery.getResultList()).thenReturn(citationRows);
        when(em.createNativeQuery(any(String.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("LEFT JOIN public.qa_llm_message")) {
                return rawQuery;
            }
            if (sql.contains("SELECT COUNT(*) FROM public.qa_llm_message")) {
                return countQuery;
            }
            if (sql.contains("WHERE citation_id IN")) {
                return byIdsQuery;
            }
            if (sql.contains("WHERE citation_id = ?")) {
                return byIdQuery;
            }
            if (sql.contains("WHERE answer_version_id = ?")) {
                return sentQuery;
            }
            throw new IllegalArgumentException("Unexpected query: " + sql);
        });
        var reader = new JpaContentReader(em,
                new JpaAnswerBasisRepository(em, new StreamPayloadCodec()), mock(MaterialSourcePorts.class));
        QaPorts.AnswerContent raw = reader.readAnswerContent(answerId);
        assertThat(raw.thinking()).isEqualTo(thinking);
        assertThat(raw.content()).isEqualTo(content);
        var citations = reader.citationsByAnswer(answerId);
        assertThat(citations).hasSize(1);
        assertThat(citations.getFirst().citationId()).isEqualTo(citationId);
        assertThat(citations.getFirst().ordinal()).isEqualTo(1);
        assertThat(citations.getFirst().locators()).singleElement()
                .satisfies(locator -> assertThat(locator.unitRef()).isEqualTo("p=1"));
        assertThat(reader.citation(citationId)).isPresent();
        assertThat(reader.citationsByIds(List.of(citationId))).hasSize(1);
    }
}
