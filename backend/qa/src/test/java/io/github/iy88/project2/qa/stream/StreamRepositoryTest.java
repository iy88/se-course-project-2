package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StreamRepositoryTest {
    @Test
    void persistCitationsStoresOnlyNewRowsWithSequentialOrdinalsAndSanitizedLocators() {
        UUID answerId = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<Integer> ordinals = new ArrayList<>();
        List<String> locatorJson = new ArrayList<>();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Object[] params = new Object[16];
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenAnswer(parameter -> {
                params[parameter.getArgument(0, Integer.class)] = parameter.getArgument(1);
                return query;
            });
            when(query.getResultList()).thenAnswer(ignored -> {
                if (sql.contains("SELECT answer_version_id FROM public.qa_citation")) {
                    return List.of();
                }
                return List.of();
            });
            when(query.getSingleResult()).thenReturn(-1);
            when(query.executeUpdate()).thenAnswer(ignored -> {
                if (sql.contains("INSERT INTO public.qa_citation")) {
                    ordinals.add((Integer) params[10]);
                    locatorJson.add((String) params[9]);
                }
                return 1;
            });
            return query;
        });
        StreamRepository repository = new StreamRepository(em);
        QaViews.CitationView firstView = view(first, answerId, " ", 0, 2);
        QaViews.CitationView secondView = view(second, answerId, "p=2", 0, 2);

        repository.persistCitations(answerId, List.of(firstView, firstView, secondView));

        assertThat(ordinals).containsExactly(0, 1);
        assertThat(locatorJson).containsExactly("[]",
                "[{\"unitRef\":\"p=2\",\"start\":0,\"end\":2}]");
    }

    @Test
    void linkCitationsDeduplicatesInDeclaredOrderAndRejectsUnknownCitations() {
        UUID answerId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<String> inserted = new ArrayList<>();
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Object[] params = new Object[16];
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenAnswer(parameter -> {
                params[parameter.getArgument(0, Integer.class)] = parameter.getArgument(1);
                return query;
            });
            when(query.getResultList()).thenAnswer(ignored -> {
                if (sql.contains("SELECT answer_version_id FROM public.qa_citation")) {
                    return List.of(answerId);
                }
                return List.of();
            });
            when(query.executeUpdate()).thenAnswer(ignored -> {
                if (sql.contains("INSERT INTO public.qa_part_citation")) {
                    inserted.add(params[2] + ":" + params[3]);
                }
                return 1;
            });
            return query;
        });
        StreamRepository repository = new StreamRepository(em);
        repository.linkCitations(new StreamEvents.Delta(answerId, partId, "MATERIAL", "正文",
                List.of(second, first, second)));

        assertThat(inserted).containsExactly(second + ":0", first + ":1");

        EntityManager missingEm = mock(EntityManager.class);
        when(missingEm.createNativeQuery(anyString())).thenAnswer(invocation -> {
            Query query = mock(Query.class);
            when(query.setParameter(anyInt(), any())).thenReturn(query);
            when(query.getResultList()).thenReturn(List.of());
            return query;
        });
        StreamRepository missing = new StreamRepository(missingEm);
        assertThatThrownBy(() -> missing.linkCitations(new StreamEvents.Delta(answerId, partId,
                "MATERIAL", "正文", List.of(first)))).isInstanceOfSatisfying(
                StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));
    }

    private static QaViews.CitationView view(UUID citationId, UUID answerId, String unitRef,
            Integer start, Integer end) {
        return new QaViews.CitationView(citationId, answerId, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "Title", "file.pdf", null,
                List.of(new QaViews.LocatorView(unitRef, start, end)), "AVAILABLE");
    }
}
