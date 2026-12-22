package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;

import jakarta.persistence.EntityManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only projection of authoritative raw answer content, sent sources and legally cited
 * metadata. Current answers read the content and thinking channels from qa_llm_message.
 */
public final class JpaContentReader implements QaPorts.ContentReader {
    private final EntityManager em;
    private final JpaAnswerBasisRepository basis;

    public JpaContentReader(EntityManager em, JpaAnswerBasisRepository basis) {
        this.em = Objects.requireNonNull(em, "em is required");
        this.basis = Objects.requireNonNull(basis, "basis is required");
    }

    @Override
    public QaPorts.AnswerContent readAnswerContent(UUID answerVersionId) {
        if (answerVersionId == null) {
            throw new IllegalArgumentException("answerVersionId is required");
        }
        List<?> rows = em.createNativeQuery("""
                SELECT m.content, m.thinking, a.state
                FROM public.qa_answer_version a
                LEFT JOIN public.qa_llm_message m ON m.answer_version_id = a.id
                WHERE a.id = ?
                """).setParameter(1, answerVersionId).getResultList();
        if (rows.isEmpty()) {
            throw QaFailure.unavailable();
        }
        Object[] row = (Object[]) rows.getFirst();
        if (row[0] == null) {
            // A failed attempt can end before the first model call. A completed one must have output.
            if ("COMPLETED".equals(row[2])) {
                throw QaFailure.unavailable();
            }
            return new QaPorts.AnswerContent(answerVersionId, null, "");
        }
        return new QaPorts.AnswerContent(answerVersionId, (String) row[1], (String) row[0]);
    }

    @Override
    public List<QaPorts.CitationRecord> sentSources(UUID answerVersionId) {
        return basis.sentSources(answerVersionId);
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByAnswer(UUID answerVersionId) {
        if (answerVersionId == null) {
            return List.of();
        }
        List<QaPorts.CitationRecord> sent = basis.sentSources(answerVersionId);
        if (sent.isEmpty()) {
            return List.of();
        }
        QaPorts.AnswerContent content = readAnswerContent(answerVersionId);
        Set<Integer> cited = QaCitationMarkers.citedOrdinals(content.content());
        if (cited.isEmpty()) {
            return List.of();
        }
        return sent.stream()
                .filter(record -> cited.contains(record.ordinal()))
                .toList();
    }

    @Override
    public Optional<QaPorts.CitationRecord> citation(UUID citationId) {
        if (citationId == null) {
            return Optional.empty();
        }
        Optional<QaPorts.CitationRecord> found = basis.citation(citationId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        QaPorts.CitationRecord record = found.get();
        Set<UUID> legal = legalCitationIds(record.answerVersionId());
        return legal.contains(record.citationId()) ? found : Optional.empty();
    }

    @Override
    public List<QaPorts.CitationRecord> citationsByIds(Collection<UUID> citationIds) {
        if (citationIds == null || citationIds.isEmpty()) {
            return List.of();
        }
        List<Object[]> rows = basis.citationRowsByIds(citationIds);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, Set<UUID>> legalByAnswer = new LinkedHashMap<>();
        List<QaPorts.CitationRecord> result = new ArrayList<>();
        for (Object[] row : rows) {
            QaPorts.CitationRecord record = basis.citationRecord(row);
            if (record.answerVersionId() == null) {
                continue;
            }
            Set<UUID> legal = legalByAnswer.computeIfAbsent(record.answerVersionId(),
                    this::legalCitationIds);
            if (legal.contains(record.citationId())) {
                result.add(record);
            }
        }
        return List.copyOf(result);
    }

    private Set<UUID> legalCitationIds(UUID answerVersionId) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (QaPorts.CitationRecord record : citationsByAnswer(answerVersionId)) {
            ids.add(record.citationId());
        }
        return ids;
    }

    public List<QaBasisEntry> readAnswerBasis(UUID answerVersionId) {
        return basis.readAnswerBasis(answerVersionId);
    }
}
