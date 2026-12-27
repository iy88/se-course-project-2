package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationAvailability;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JpaContentReaderTest {
    @Test
    void batchedMessagesPreserveBothChannelsAndRejectMissingOrUnsealedAnswers() {
        UUID complete = UUID.randomUUID();
        UUID pending = UUID.randomUUID();
        var statements = new ArrayList<String>();
        var rows = new ArrayList<Object[]>();
        rows.add(new Object[] {null, null, "QUEUED", null, null, null, pending});
        rows.add(new Object[] {"正文", "思考", "COMPLETED", "COMPLETED", java.time.Instant.now(), complete, complete});
        var entities = em(statements, rows, List.of(), List.of(), List.of(), List.of());
        var reader = new JpaContentReader(entities, mock(JpaAnswerBasisRepository.class), mock(MaterialSourcePorts.class));
        var ids = List.of(complete, pending);
        assertThat(reader.contentByAnswer(ids)).containsEntry(complete, new QaPorts.AnswerContent(complete, "思考", "正文"))
                .containsEntry(pending, new QaPorts.AnswerContent(pending, null, ""));
        assertThat(statements).hasSize(1);
        rows.getLast()[4] = null;
        assertThatThrownBy(() -> reader.contentByAnswer(ids)).isInstanceOf(io.github.iy88.project2.qa.QaFailure.class);
        rows.removeLast();
        assertThatThrownBy(() -> reader.contentByAnswer(ids)).isInstanceOf(io.github.iy88.project2.qa.QaFailure.class);
    }

    @Test
    void sourceSummariesResolveOneBatchAcrossAnswersAndKeepUnknownOnDependencyFailure() {
        UUID firstAnswer = UUID.randomUUID();
        UUID secondAnswer = UUID.randomUUID();
        UUID firstCitation = UUID.randomUUID();
        UUID secondCitation = UUID.randomUUID();
        UUID oldCitation = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        UUID oldFile = UUID.randomUUID();
        List<Object[]> rows = List.of(citationRow(secondCitation, secondAnswer, material, version, file, 0),
                citationRow(firstCitation, firstAnswer, material, version, file, 0),
                citationRow(oldCitation, firstAnswer, material, version, oldFile, 1));
        List<String> statements = new ArrayList<>();
        EntityManager em = em(statements, List.of(), rows, List.of(), List.of(), List.of());
        MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
        var current = new CitationSource(material, version, file);
        var replaced = new CitationSource(material, version, oldFile);
        Set<CitationSource> requested = Set.of(current, replaced);
        when(materials.citationAvailability(requested))
                .thenReturn(Map.of(current, CitationAvailability.AVAILABLE, replaced, CitationAvailability.UNAVAILABLE));
        var reader = new JpaContentReader(em, new JpaAnswerBasisRepository(em, new StreamPayloadCodec()), materials);

        assertThat(reader.sentSourcesForAnswers(List.of(firstAnswer, secondAnswer)))
                .extracting(QaPorts.CitationRecord::citationId)
                .containsExactlyInAnyOrder(firstCitation, oldCitation, secondCitation);
        assertThat(statements).hasSize(1);
        assertThat(statements.getFirst()).contains("WHERE answer_version_id IN (?, ?)");
        statements.clear();
        var summaries = reader.sourceSummaries(List.of(firstAnswer, secondAnswer));

        assertThat(summaries).extracting(QaViews.CitationView::citationId)
                .containsExactly(firstCitation, oldCitation, secondCitation);
        assertThat(summaries).extracting(QaViews.CitationView::availability)
                .containsExactly("AVAILABLE", "UNAVAILABLE", "AVAILABLE");
        assertThat(statements).hasSize(1);
        assertThat(statements.getFirst()).contains("WHERE answer_version_id IN (?, ?)");
        verify(materials).citationAvailability(requested);
        verifyNoMoreInteractions(materials);

        when(materials.citationAvailability(requested)).thenThrow(new IllegalStateException("fixture unavailable"));
        assertThat(reader.sourceSummaries(List.of(firstAnswer, secondAnswer)))
                .extracting(QaViews.CitationView::availability).containsExactly("UNKNOWN", "UNKNOWN", "UNKNOWN");
    }

    @ParameterizedTest
    @ValueSource(strings = { "正文。[cite:3]", "正文 [cite:3]。" })
    void readsRawChannelsAndAuthorizesOnlyLegalCitedOrdinals(String sentence) {
        UUID answerId = UUID.randomUUID();
        UUID citation1 = UUID.randomUUID();
        UUID citation3 = UUID.randomUUID();
        UUID citation5 = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        List<Object[]> citations = List.of(
                citationRow(citation1, answerId, material, version, file, 0),
                citationRow(citation3, answerId, material, version, file, 2),
                citationRow(citation5, answerId, material, version, file, 4));
        String content = "[cite:5]\n" + sentence + "\n[cite:0,5]\n\n说明。\n[cite:1,99]\r\n\r\n"
                + "```text\n[cite:5]\n```\n\n[cite:01]\n行内 [cite:3]";
        List<String> statements = new ArrayList<>();
        EntityManager em = em(statements,
                List.<Object[]>of(new Object[] { content, "思考", "COMPLETED", "COMPLETED", "sealed", answerId }),
                citations, citations.stream().filter(row -> row[0].equals(citation3)).toList(),
                citations.stream().filter(row -> List.of(citation5, citation1).contains(row[0])).toList(),
                List.of());
        JpaContentReader reader = new JpaContentReader(em,
                new JpaAnswerBasisRepository(em, new StreamPayloadCodec()), mock(MaterialSourcePorts.class));

        QaPorts.AnswerContent raw = reader.readAnswerContent(answerId);
        assertThat(raw.thinking()).isEqualTo("思考");
        assertThat(raw.content()).isEqualTo(content);

        assertThat(reader.sentSources(answerId)).extracting(QaPorts.CitationRecord::citationId)
                .containsExactly(citation1, citation3, citation5);
        assertThat(reader.citationsByAnswer(answerId)).extracting(QaPorts.CitationRecord::citationId)
                .containsExactly(citation1, citation3);
        assertThat(reader.citationsByAnswer(answerId)).extracting(QaPorts.CitationRecord::ordinal)
                .containsExactly(1, 3);
        assertThat(reader.citation(citation3)).isPresent();
        assertThat(reader.citation(citation3).orElseThrow().locators())
                .containsExactly(new QaPorts.Locator("p=1", 0, 4));
        assertThat(reader.citation(citation5)).isEmpty();
        assertThat(reader.citationsByIds(List.of(citation5, citation1)))
                .extracting(QaPorts.CitationRecord::citationId).containsExactly(citation1);
        assertThat(statements).anyMatch(sql -> sql.contains("JOIN public.qa_llm_message"));
        assertThat(statements).allMatch(sql -> sql.contains("qa_llm_message")
                || sql.contains("qa_citation") || sql.contains("qa_answer_basis"));
    }

    @Test
    void completedAnswerCannotExposeMissingBlankOrUnsealedContent() {
        UUID id = UUID.randomUUID();
        for (String text : new String[] {null, " ", "incomplete"}) {
            EntityManager em = em(new ArrayList<>(), List.<Object[]>of(
                    new Object[] {text, null, "COMPLETED", "STREAMING", null, id}),
                    List.of(), List.of(), List.of(), List.of());
            var reader = new JpaContentReader(em, new JpaAnswerBasisRepository(em, new StreamPayloadCodec()),
                    mock(MaterialSourcePorts.class));
            assertThatThrownBy(() -> reader.readAnswerContent(id))
                    .isInstanceOf(io.github.iy88.project2.qa.QaFailure.class);
        }
    }

    @Test
    void sentSourcesWithoutRawMessageAreNeverLegalCitationsOrParts() {
        UUID answerId = UUID.randomUUID();
        UUID citation = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        List<Object[]> citations = List.<Object[]>of(
                citationRow(citation, answerId, material, version, file, 0));
        EntityManager em = em(new ArrayList<>(), List.<Object[]>of(new Object[] { null, null, "RUNNING" }),
                citations, citations, citations, List.of());
        JpaContentReader reader = new JpaContentReader(em,
                new JpaAnswerBasisRepository(em, new StreamPayloadCodec()), mock(MaterialSourcePorts.class));

        assertThat(reader.sentSources(answerId)).hasSize(1);
        assertThat(reader.citationsByAnswer(answerId)).isEmpty();
        assertThat(reader.citation(citation)).isEmpty();
        assertThat(reader.citationsByIds(List.of(citation))).isEmpty();
        QaPorts.AnswerContent content = reader.readAnswerContent(answerId);
        assertThat(content.thinking()).isNull();
        assertThat(content.content()).isEmpty();
    }

    @Test
    void readsAnswerBasisFromBasisRowsInOrdinalOrderWithoutCitationFallback() {
        UUID answerId = UUID.randomUUID();
        UUID materialA = UUID.randomUUID();
        UUID materialB = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB = UUID.randomUUID();
        List<String> statements = new ArrayList<>();
        List<Object[]> citations = List.<Object[]>of(citationRow(UUID.randomUUID(), answerId,
                materialB, versionB, UUID.randomUUID(), 0));
        EntityManager em = em(statements, List.of(), citations, citations, citations,
                List.<Object[]>of(new Object[] { versionA, materialA },
                        new Object[] { versionB, materialB }));
        JpaContentReader reader = new JpaContentReader(em,
                new JpaAnswerBasisRepository(em, new StreamPayloadCodec()), mock(MaterialSourcePorts.class));

        assertThat(reader.readAnswerBasis(answerId)).containsExactly(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB));
        assertThat(statements).anyMatch(sql -> sql.contains("ORDER BY c.ordinal"));
        assertThat(statements).anyMatch(sql -> sql.contains("FROM public.qa_answer_basis"));
        assertThat(statements).noneMatch(sql -> sql.contains("COALESCE(b.material_id"));

        List<String> fallbackStatements = new ArrayList<>();
        EntityManager fallbackEm = em(fallbackStatements, List.of(), citations, citations,
                citations, List.of());
        JpaContentReader fallbackReader = new JpaContentReader(fallbackEm,
                new JpaAnswerBasisRepository(fallbackEm, new StreamPayloadCodec()), mock(MaterialSourcePorts.class));
        assertThat(fallbackReader.readAnswerBasis(answerId)).isEmpty();
        assertThat(fallbackReader.readAnswerBasis(null)).isEmpty();
        assertThat(fallbackStatements).noneMatch(sql -> sql.contains("DISTINCT ON"));
    }

    private static Object[] citationRow(UUID citationId, UUID answerId, UUID materialId,
            UUID materialVersionId, UUID fileId, int zeroBasedOrdinal) {
        return new Object[] { citationId, answerId, materialId, materialVersionId, fileId,
                "资料", "file.pdf", "课程",
                "[{\"unitRef\":\"p=1\",\"start\":0,\"end\":4},"
                        + "{\"unitRef\":\" \",\"start\":0,\"end\":2}]",
                zeroBasedOrdinal };
    }

    private static EntityManager em(List<String> statements, List<?> rawMessages,
            List<Object[]> citations, List<Object[]> oneCitation,
            List<Object[]> selectedCitations, List<Object[]> basis) {
        EntityManager em = mock(EntityManager.class);
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            statements.add(sql);
            Query query = mock(Query.class);
            when(query.setParameter(anyString(), any())).thenReturn(query);
            Object[] params = new Object[8];
            when(query.setParameter(anyInt(), any())).thenAnswer(parameter -> {
                params[parameter.getArgument(0, Integer.class)] = parameter.getArgument(1);
                return query;
            });
            when(query.getResultList()).thenAnswer(ignored -> {
                if (sql.contains("LEFT JOIN public.qa_llm_message")) {
                    return rawMessages;
                }
                if (sql.contains("FROM public.qa_answer_basis")) {
                    return basis;
                }
                if (sql.contains("WHERE citation_id IN")) {
                    return selectedCitations;
                }
                if (sql.contains("WHERE citation_id = ?")) {
                    return oneCitation.stream()
                            .filter(row -> Objects.equals(row[0], params[1]))
                            .toList();
                }
                if (sql.contains("FROM public.qa_citation")) {
                    return citations;
                }
                return List.of();
            });
            when(query.getSingleResult()).thenReturn(null);
            return query;
        });
        return em;
    }
}
