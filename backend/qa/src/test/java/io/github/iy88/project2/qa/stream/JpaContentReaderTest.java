package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaContentReaderTest {
    @Test
    void ordersCitationsByOrdinalAndFiltersInvalidLegacyLocators() {
        UUID answerId = UUID.randomUUID();
        UUID partId = UUID.randomUUID();
        UUID citationOne = UUID.randomUUID();
        UUID citationTwo = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        List<String> sqlStatements = new ArrayList<>();
        Query parts = query(List.<Object[]>of(new Object[] { partId, "MATERIAL", "正文" }));
        Query partCitations = query(List.<Object[]>of(
                new Object[] { partId, citationTwo }, new Object[] { partId, citationOne }));
        Query answerCitations = query(List.<Object[]>of(new Object[] { citationTwo, answerId,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "资料", "file.pdf",
                "课程", legacyLocatorArray(), 3 }));
        Query oneCitation = query(List.<Object[]>of(new Object[] { citationOne, answerId,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "资料", "file.pdf",
                null, "{\"unitRef\":\"p=2\"}", null }));
        Query selectedCitations = query(List.<Object[]>of(new Object[] { citationTwo, answerId,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "资料", "file.pdf",
                null, "{\"locators\":[{\"unitRef\":\"p=3\",\"start\":0,\"end\":2},"
                        + "{\"unitRef\":\"\"}]}", 3 }));
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            sqlStatements.add(sql);
            if (sql.contains("FROM public.qa_answer_part")) {
                return parts;
            }
            if (sql.contains("pc.part_id")) {
                return partCitations;
            }
            if (sql.contains("WHERE citation_id IN")) {
                return selectedCitations;
            }
            if (sql.contains("WHERE citation_id = ?")) {
                return oneCitation;
            }
            return answerCitations;
        });
        JpaContentReader reader = new JpaContentReader(em, new StreamPayloadCodec());

        List<QaPorts.AnswerPart> partsResult = reader.parts(answerId);
        assertThat(partsResult).singleElement().satisfies(part -> {
            assertThat(part.kind()).isEqualTo(QaPorts.PartKind.MATERIAL);
            assertThat(part.citationIds()).containsExactly(citationTwo, citationOne);
        });
        List<QaPorts.CitationRecord> citations = reader.citationsByAnswer(answerId);
        assertThat(citations).singleElement().satisfies(citation -> assertThat(citation.locators())
                .containsExactly(new QaPorts.Locator("p=1", 0, 4),
                        new QaPorts.Locator("p=5", 0, 4)));
        assertThat(citations.getFirst().view().ordinal()).isEqualTo(4);
        assertThat(reader.citation(citationOne)).get().satisfies(citation ->
                assertThat(citation.locators()).containsExactly(
                        new QaPorts.Locator("p=2", null, null)));
        assertThat(reader.citationsByIds(List.of(citationTwo))).singleElement().satisfies(citation ->
                assertThat(citation.locators()).containsExactly(
                        new QaPorts.Locator("p=3", 0, 2)));
        assertThat(sqlStatements).anyMatch(sql -> sql.contains("ORDER BY ordinal NULLS LAST"));
        assertThat(sqlStatements).anyMatch(sql -> sql.contains(
                "ORDER BY pc.part_id, pc.ordinal NULLS LAST, pc.citation_id"));
    }

    @Test
    void readsAnswerBasisWithCitationFallbackForLegacyRows() {
        UUID answerId = UUID.randomUUID();
        UUID materialA = UUID.randomUUID();
        UUID materialC = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB = UUID.randomUUID();
        UUID versionC = UUID.randomUUID();
        EntityManager em = mock(EntityManager.class);
        Query basis = query(List.<Object[]>of(new Object[] { versionA, materialA },
                new Object[] { versionB, null }));
        Query legacy = query(List.<Object[]>of(new Object[] { versionC, materialC }));
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM public.qa_answer_basis") ? basis : legacy;
        });
        JpaContentReader reader = new JpaContentReader(em, new StreamPayloadCodec());

        assertThat(reader.readAnswerBasis(answerId)).containsExactly(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(null, versionB));
        assertThat(reader.readAnswerBasis(null)).isEmpty();

        when(legacy.getResultList()).thenReturn(List.<Object[]>of(new Object[] { versionC, materialC }));
        EntityManager fallbackEm = mock(EntityManager.class);
        Query emptyBasis = query(List.of());
        Query fallbackLegacy = query(List.<Object[]>of(new Object[] { versionC, materialC }));
        when(fallbackEm.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM public.qa_answer_basis") ? emptyBasis : fallbackLegacy;
        });
        JpaContentReader fallbackReader = new JpaContentReader(fallbackEm, new StreamPayloadCodec());
        assertThat(fallbackReader.readAnswerBasis(answerId)).containsExactly(
                new QaBasisEntry(materialC, versionC));
    }

    private static String legacyLocatorArray() {
        return "["
                + "{\"unitRef\":\"p=1\",\"start\":0,\"end\":4},"
                + "{\"unitRef\":\" \",\"start\":0,\"end\":2},"
                + "{\"unitRef\":\"p=2\",\"start\":-1,\"end\":2},"
                + "{\"unitRef\":\"p=3\",\"start\":5,\"end\":2},"
                + "{\"unitRef\":\"p=4\",\"start\":1,\"end\":null},"
                + "{\"unitRef\":\"p=5\",\"start\":0,\"end\":4},"
                + "{\"unitRef\":\"p=1\",\"start\":0,\"end\":4}"
                + "]";
    }

    private static Query query(List<?> rows) {
        Query query = mock(Query.class);
        when(query.setParameter(anyInt(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(rows);
        return query;
    }
}
