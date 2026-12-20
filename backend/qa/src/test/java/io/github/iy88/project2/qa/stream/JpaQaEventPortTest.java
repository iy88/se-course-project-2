package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
        var port = new JpaQaEventPort(mutation, repository, new StreamPayloadCodec(),
                new AfterCommitStreamWake((id, seq) -> wakes.add(id + ":" + seq)),
                Clock.fixed(now, ZoneOffset.UTC));
        TransactionSynchronizationManager.initSynchronization();
        try {
            long seq = port.appendInTx(sessionId, answerId, StreamEvents.DELTA,
                    new StreamEvents.Delta(answerId, UUID.randomUUID(), "GENERAL", "文本", List.of()));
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
        var port = new JpaQaEventPort(mutation, repository, new StreamPayloadCodec(),
                new AfterCommitStreamWake((id, seq) -> { }), Clock.systemUTC());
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
    void contentReaderProjectsPartsCitationsAndLocators() {
        UUID answerId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID citationId = UUID.randomUUID();
        var em = mock(jakarta.persistence.EntityManager.class);
        var partsQuery = mock(jakarta.persistence.Query.class);
        var partCitationsQuery = mock(jakarta.persistence.Query.class);
        var citationQuery = mock(jakarta.persistence.Query.class);
        when(partsQuery.setParameter(anyInt(), any())).thenReturn(partsQuery);
        when(partsQuery.getResultList()).thenReturn(List.<Object[]>of(
                new Object[] { partId, "GENERAL", "正文" }));
        when(partCitationsQuery.setParameter(anyInt(), any())).thenReturn(partCitationsQuery);
        when(partCitationsQuery.getResultList()).thenReturn(List.<Object[]>of(
                new Object[] { partId, citationId }));
        when(citationQuery.setParameter(anyInt(), any())).thenReturn(citationQuery);
        when(citationQuery.getResultList()).thenReturn(List.<Object[]>of(
                new Object[] { citationId, answerId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                        "资料", "file.pdf", null, "[{\"unitRef\":\"p=1\",\"start\":0,\"end\":4}]", 0 }));
        when(em.createNativeQuery(any(String.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("pc.part_id")) {
                return partCitationsQuery;
            }
            if (sql.contains("qa_citation")) {
                return citationQuery;
            }
            return partsQuery;
        });
        var reader = new JpaContentReader(em, new StreamPayloadCodec());
        var parts = reader.parts(answerId);
        assertThat(parts).hasSize(1);
        assertThat(parts.getFirst().partId()).isEqualTo(partId);
        assertThat(parts.getFirst().citationIds()).containsExactly(citationId);
        var citations = reader.citationsByAnswer(answerId);
        assertThat(citations).hasSize(1);
        assertThat(citations.getFirst().locators()).singleElement()
                .satisfies(locator -> assertThat(locator.unitRef()).isEqualTo("p=1"));
        assertThat(reader.citation(citationId)).isPresent();
        assertThat(reader.citationsByIds(List.of(citationId))).hasSize(1);
    }
}
