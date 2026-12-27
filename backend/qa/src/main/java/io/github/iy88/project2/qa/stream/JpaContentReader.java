package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.contracts.course.CoursePorts.ActiveCourseIdentity;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationAvailability;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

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
    private static final StreamPayloadCodec CODEC = new StreamPayloadCodec();
    private final EntityManager em;
    private final JpaAnswerBasisRepository basis;
    private final MaterialSourcePorts materials;

    public JpaContentReader(EntityManager em, JpaAnswerBasisRepository basis, MaterialSourcePorts materials) {
        this.em = Objects.requireNonNull(em, "em is required");
        this.basis = Objects.requireNonNull(basis, "basis is required");
        this.materials = Objects.requireNonNull(materials, "materials is required");
    }

    @Override
    public QaPorts.AnswerContent readAnswerContent(UUID answerVersionId) {
        if (answerVersionId == null) {
            throw new IllegalArgumentException("answerVersionId is required");
        }
        List<?> rows = em.createNativeQuery("""
                SELECT m.content, m.thinking, a.state, m.message_status, m.sealed_at, m.message_id
                FROM public.qa_answer_version a
                LEFT JOIN public.qa_llm_message m ON m.answer_version_id = a.id
                WHERE a.id = ?
                """).setParameter(1, answerVersionId).getResultList();
        if (rows.isEmpty()) {
            throw QaFailure.unavailable();
        }
        return content(answerVersionId, (Object[]) rows.getFirst());
    }

    @Override
    public Map<UUID, QaPorts.AnswerContent> contentByAnswer(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<?> rows = em.createNativeQuery("""
                SELECT m.content, m.thinking, a.state, m.message_status, m.sealed_at, m.message_id, a.id
                FROM public.qa_answer_version a
                LEFT JOIN public.qa_llm_message m ON m.answer_version_id = a.id
                WHERE a.id IN (:ids)
                """).setParameter("ids", ids).getResultList();
        Map<UUID, QaPorts.AnswerContent> result = new LinkedHashMap<>();
        for (Object value : rows) {
            Object[] row = (Object[]) value;
            UUID id = (UUID) row[6];
            if (result.put(id, content(id, row)) != null) {
                throw QaFailure.unavailable();
            }
        }
        if (!result.keySet().containsAll(ids)) {
            throw QaFailure.unavailable();
        }
        return result;
    }

    private static QaPorts.AnswerContent content(UUID answerVersionId, Object[] row) {
        if ("COMPLETED".equals(row[2]) && (row[0] == null || row[0].toString().isBlank()
                || !"COMPLETED".equals(row[3]) || row[4] == null || !answerVersionId.equals(row[5]))) {
            throw QaFailure.unavailable();
        }
        if (row[0] == null) {
            return new QaPorts.AnswerContent(answerVersionId, null, "");
        }
        return new QaPorts.AnswerContent(answerVersionId, (String) row[1], (String) row[0]);
    }

    @Override
    public Set<UUID> sentVersionIds(List<UUID> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(em.createQuery("""
                SELECT DISTINCT c.materialVersionId FROM CitationEntity c
                WHERE c.answerVersionId IN :ids AND c.materialVersionId IS NOT NULL
                """, UUID.class).setParameter("ids", ids).getResultList());
    }

    @Override
    public QaPorts.HistorySources historySources(UUID sessionId, List<UUID> ids) {
        if (ids.isEmpty()) {
            return new QaPorts.HistorySources(Set.of(), practicePublication(sessionId).stream()
                    .collect(java.util.stream.Collectors.toSet()));
        }
        // Re-read after the session lock. Select only dependency identities, never citation text or locators.
        var rows = em.createQuery("""
                SELECT a.id, a.courseEvidence, c.materialVersionId, s.originType, s.originSnapshot
                FROM QaSessionEntity s JOIN QaAnswerVersionEntity a ON a.sessionId = s.id
                LEFT JOIN CitationEntity c ON c.answerVersionId = a.id
                WHERE s.id = :session AND a.id IN :ids
                """, Object[].class).setParameter("session", sessionId).setParameter("ids", ids).getResultList();
        Set<ActiveCourseIdentity> publications = new LinkedHashSet<>();
        Set<UUID> seen = new LinkedHashSet<>();
        Set<UUID> versions = new LinkedHashSet<>();
        for (Object[] row : rows) {
            if (seen.add((UUID) row[0]) && row[1] != null) {
                for (SectionRef ref : CODEC.read((String) row[1], SectionRef[].class)) {
                    publications.add(new ActiveCourseIdentity(ref.courseId(), ref.contentId(), ref.publicationEpoch()));
                }
            }
            if (row[2] != null) {
                versions.add((UUID) row[2]);
            }
        }
        if (!seen.containsAll(ids)) {
            throw QaFailure.unavailable();
        }
        if ("PRACTICE".equals(rows.getFirst()[3])) {
            publications.add(CODEC.read((String) rows.getFirst()[4], PracticeOrigin.class).practice().publication());
        }
        return new QaPorts.HistorySources(versions, publications);
    }

    @Override
    public Optional<ActiveCourseIdentity> practicePublication(UUID sessionId) {
        return em.createQuery("""
                SELECT s.originSnapshot FROM QaSessionEntity s
                WHERE s.id = :session AND s.originType = 'PRACTICE'
                """, String.class).setParameter("session", sessionId).getResultList().stream()
                .findFirst().map(json -> CODEC.read(json, PracticeOrigin.class).practice().publication());
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    private record PracticeOrigin(QaPorts.PracticeSnapshot practice) { }

    @Override
    public List<SectionRef> sentCourseSources(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<?> rows = em.createNativeQuery("""
                SELECT CAST(course_evidence AS text) FROM public.qa_answer_version
                WHERE id IN (:ids) AND course_evidence IS NOT NULL
                """).setParameter("ids", ids).getResultList();
        return rows.stream().flatMap(row -> java.util.Arrays.stream(
                CODEC.read(row.toString(), SectionRef[].class))).toList();
    }

    @Override
    public List<QaPorts.CitationRecord> sentSources(UUID answerVersionId) {
        return basis.sentSources(answerVersionId);
    }

    @Override
    public List<QaPorts.CitationRecord> sentSourcesForAnswers(List<UUID> answerVersionIds) {
        return basis.sentSourcesForAnswers(answerVersionIds);
    }

    @Override
    public List<QaViews.CitationView> sourceSummaries(List<UUID> answerVersionIds) {
        Map<UUID, List<QaPorts.CitationRecord>> byAnswer = new LinkedHashMap<>();
        Set<CitationSource> sources = new LinkedHashSet<>();
        for (QaPorts.CitationRecord record : basis.sentSourcesForAnswers(answerVersionIds)) {
            byAnswer.computeIfAbsent(record.answerVersionId(), ignored -> new ArrayList<>()).add(record);
            sources.add(citationSource(record));
        }
        Map<CitationSource, CitationAvailability> availability = readAvailability(sources);
        return answerVersionIds.stream().flatMap(id -> byAnswer.getOrDefault(id, List.of()).stream())
                .map(record -> record.view(availability.getOrDefault(citationSource(record),
                        CitationAvailability.UNKNOWN).name()))
                .toList();
    }

    private Map<CitationSource, CitationAvailability> readAvailability(Set<CitationSource> sources) {
        if (sources.isEmpty()) {
            return Map.of();
        }
        try {
            return Map.copyOf(materials.citationAvailability(sources));
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    private static CitationSource citationSource(QaPorts.CitationRecord record) {
        return new CitationSource(record.materialId(), record.materialVersionId(), record.materialFileId());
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
