package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StreamRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

    @Test
    void persistSourcesStoresAllSentSourcesWithOriginalOrdinalsAndBasis() {
        UUID answerId = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<Integer> ordinals = new ArrayList<>();
        List<String> locatorJson = new ArrayList<>();
        List<String> basisVersions = new ArrayList<>();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Object[] params = new Object[16];
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenAnswer(parameter -> {
                params[parameter.getArgument(0, Integer.class)] = parameter.getArgument(1);
                return query;
            });
            when(query.getResultList()).thenAnswer(ignored -> List.of());
            when(query.executeUpdate()).thenAnswer(ignored -> {
                if (sql.contains("INSERT INTO public.qa_citation")) {
                    ordinals.add((Integer) params[10]);
                    locatorJson.add((String) params[9]);
                } else if (sql.contains("INSERT INTO public.qa_answer_basis")) {
                    basisVersions.add(params[2].toString());
                }
                return 1;
            });
            return query;
        });
        StreamRepository repository = new StreamRepository(em);
        QaViews.CitationView uncited = view(first, answerId, " ", 0, 2, 1);
        QaViews.CitationView citedSparse = view(second, answerId, "p=3", 0, 2, 3);

        repository.persistSources(new StreamEvents.Sources(answerId, true,
                List.of(citedSparse.materialVersionId()), List.of(),
                List.of(uncited, citedSparse), List.of()));

        assertThat(ordinals).containsExactly(0, 2);
        assertThat(locatorJson).containsExactly("[]",
                "[{\"unitRef\":\"p=3\",\"start\":0,\"end\":2}]");
        assertThat(basisVersions).containsExactly(uncited.materialVersionId().toString(),
                citedSparse.materialVersionId().toString());
    }

    @Test
    void persistSourcesRejectsInvalidSourcesWithoutWriting() {
        UUID answerId = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        StreamRepository repository = new StreamRepository(em);
        QaViews.CitationView invalid = new QaViews.CitationView(UUID.randomUUID(), answerId,
                null, UUID.randomUUID(), UUID.randomUUID(), "T", "f.pdf", null, List.of(),
                "AVAILABLE", 1);
        QaViews.CitationView missingOrdinal = view(UUID.randomUUID(), answerId, "p=1", 0, 1, null);
        for (QaViews.CitationView source : List.of(invalid, missingOrdinal)) {
            assertThatThrownBy(() -> repository.persistSources(new StreamEvents.Sources(answerId,
                    true, List.of(), List.of(), List.of(source), List.of())))
                    .isInstanceOfSatisfying(StreamException.class,
                            failure -> assertThat(failure.code())
                                    .isEqualTo(StreamException.Code.INVALID_REQUEST));
        }
        assertThatThrownBy(() -> repository.persistSources(new StreamEvents.Sources(null, true,
                List.of(), List.of(), List.of(), List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        verify(em, never()).createNativeQuery(anyString());
        verify(em, never()).persist(any());
    }

    @Test
    void persistSourcesRejectsCitationOwnedByAnotherAnswerWithoutInserting() {
        UUID answerId = UUID.randomUUID();
        UUID otherAnswer = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenReturn(query);
            when(query.getResultList()).thenReturn(List.of(otherAnswer));
            return query;
        });
        StreamRepository repository = new StreamRepository(em);
        QaViews.CitationView citation = view(UUID.randomUUID(), answerId, "p=1", 0, 1, 1);

        assertThatThrownBy(() -> repository.persistSources(new StreamEvents.Sources(answerId,
                true, List.of(citation.materialVersionId()), List.of(), List.of(citation),
                List.of())))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        verify(em, never()).createNativeQuery(contains("INSERT INTO"));
    }

    @Test
    void addEventValidatesCurrentTwoChannelDeltaContract() {
        UUID sessionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        StreamRepository repository = new StreamRepository(em);
        String unknownChannel = "{\"answerVersionId\":\"" + answerId
                + "\",\"channel\":\"OTHER\",\"textAppend\":\"x\"}";
        String wrongAnswer = "{\"answerVersionId\":\"" + UUID.randomUUID()
                + "\",\"channel\":\"CONTENT\",\"textAppend\":\"x\"}";
        String missingFields = "{\"textAppend\":\"x\"}";
        String nullChannel = "{\"answerVersionId\":\"" + answerId
                + "\",\"channel\":null,\"textAppend\":\"x\"}";
        String extraField = "{\"answerVersionId\":\"" + answerId
                + "\",\"channel\":\"CONTENT\",\"textAppend\":\"x\",\"partId\":\"old\"}";
        String emptyText = "{\"answerVersionId\":\"" + answerId
                + "\",\"channel\":\"CONTENT\",\"textAppend\":\"\"}";

        for (String payload : List.of(unknownChannel, wrongAnswer, missingFields, nullChannel,
                extraField, emptyText)) {
            assertThatThrownBy(() -> repository.addEvent(sessionId, 1, StreamEvents.DELTA,
                    answerId, payload, NOW))
                    .isInstanceOfSatisfying(StreamException.class,
                            failure -> assertThat(failure.code())
                                    .isEqualTo(StreamException.Code.INVALID_REQUEST));
        }
        assertThatThrownBy(() -> repository.addEvent(sessionId, 0, StreamEvents.COMPLETED,
                answerId, "{\"state\":\"COMPLETED\"}", NOW))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        verify(em, never()).persist(any());

        String valid = "{\"answerVersionId\":\"" + answerId
                + "\",\"channel\":\"THINKING\",\"textAppend\":\" \"}";
        repository.addEvent(sessionId, 1, StreamEvents.DELTA, answerId, valid, NOW);
        verify(em).persist(any(StreamEventEntity.class));
    }

    private static QaViews.CitationView view(UUID citationId, UUID answerId, String unitRef,
            Integer start, Integer end, Integer ordinal) {
        return new QaViews.CitationView(citationId, answerId, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "Title", "file.pdf", null,
                List.of(new QaViews.LocatorView(unitRef, start, end)), "AVAILABLE", ordinal);
    }
}
