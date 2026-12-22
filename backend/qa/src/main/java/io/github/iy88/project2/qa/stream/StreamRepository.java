package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaViews;

import jakarta.persistence.EntityManager;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** JPA persistence for stream events, batch credentials, and bounded retention cleanup. */
public class StreamRepository {
    private final EntityManager em;
    private final StreamPayloadCodec codec = new StreamPayloadCodec();

    public StreamRepository(EntityManager em) {
        this.em = em;
    }

    public void addEvent(UUID sessionId, long seq, String eventType, UUID answerVersionId,
            String payloadJson, Instant createdAt) {
        em.persist(new StreamEventEntity(sessionId, seq, eventType, answerVersionId, payloadJson,
                createdAt));
    }

    List<StreamEventEntity> readAfterEntities(UUID sessionId, long afterSeq, int limit) {
        return em.createQuery("SELECT e FROM StreamEventEntity e WHERE e.sessionId = :sessionId"
                + " AND e.seq > :afterSeq ORDER BY e.seq", StreamEventEntity.class)
                .setParameter("sessionId", sessionId)
                .setParameter("afterSeq", afterSeq)
                .setMaxResults(limit)
                .getResultList();
    }

    Optional<StreamEventEntity> findTerminalEntity(UUID sessionId, UUID answerVersionId) {
        return em.createQuery("SELECT e FROM StreamEventEntity e WHERE e.sessionId = :sessionId"
                + " AND e.answerVersionId = :answerVersionId AND e.eventType IN :types"
                + " ORDER BY e.seq DESC", StreamEventEntity.class)
                .setParameter("sessionId", sessionId)
                .setParameter("answerVersionId", answerVersionId)
                .setParameter("types", List.of(StreamEvents.COMPLETED, StreamEvents.FAILED))
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    Optional<String> findBatchHash(UUID generationId, UUID attemptId, long batchNo) {
        return Optional.ofNullable(em.find(StreamBatchEntity.class,
                new StreamBatchEntity.Key(generationId, attemptId, batchNo))).map(StreamBatchEntity::payloadHash);
    }

    void addBatch(UUID generationId, UUID attemptId, long producerExecutionEpoch, long batchNo,
            String payloadHash, Instant committedAt) {
        em.persist(new StreamBatchEntity(generationId, attemptId, producerExecutionEpoch, batchNo,
                payloadHash, committedAt));
        em.flush();
    }

    void persistSources(StreamEvents.Sources sources) {
        // Native upserts keep answer-basis deduplication atomic and preserve legacy material_id.
        for (var source : sources.sourceSummaries()) {
            validateSource(sources.answerVersionId(), source);
            em.createNativeQuery("""
                    INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id,
                      material_id)
                    VALUES (?, ?, ?)
                    ON CONFLICT (answer_version_id, material_version_id) DO UPDATE
                    SET material_id = COALESCE(public.qa_answer_basis.material_id,
                      EXCLUDED.material_id)
                    """).setParameter(1, source.answerVersionId())
                    .setParameter(2, source.materialVersionId()).setParameter(3, source.materialId())
                    .executeUpdate();
        }
    }

    private static void validateSource(UUID answerVersionId, QaViews.CitationView source) {
        if (source == null || !answerVersionId.equals(source.answerVersionId())
                || source.materialId() == null || source.materialVersionId() == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "answer basis source is invalid");
        }
    }

    /**
     * Inserts metadata only for evidence actually cited by the answer. Existing rows and legacy
     * null ordinals are preserved; new rows retain the citation number assigned in the prompt.
     */
    void persistCitations(UUID answerVersionId, List<QaViews.CitationView> citations) {
        if (citations == null || citations.isEmpty()) {
            return;
        }
        int nextOrdinal = nextCitationOrdinal(answerVersionId);
        Set<UUID> handled = new LinkedHashSet<>();
        for (QaViews.CitationView citation : citations) {
            validateCitation(answerVersionId, citation);
            if (!handled.add(citation.citationId())) {
                continue;
            }
            Optional<UUID> existing = citationAnswer(citation.citationId());
            if (existing.isPresent()) {
                if (!answerVersionId.equals(existing.get())) {
                    throw new StreamException(StreamException.Code.INVALID_REQUEST,
                            "citation belongs to another answer");
                }
                continue;
            }
            int ordinal = citation.ordinal() == null ? nextOrdinal : citation.ordinal() - 1;
            insertCitation(citation, ordinal);
            nextOrdinal = Math.max(nextOrdinal, ordinal + 1);
        }
    }

    private static void validateCitation(UUID answerVersionId, QaViews.CitationView citation) {
        if (citation == null || citation.citationId() == null
                || !answerVersionId.equals(citation.answerVersionId())
                || citation.materialId() == null || citation.materialVersionId() == null
                || citation.materialFileId() == null
                || citation.ordinal() != null && citation.ordinal() <= 0) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "citation metadata is invalid");
        }
    }

    private int nextCitationOrdinal(UUID answerVersionId) {
        Object value = em.createNativeQuery("SELECT COALESCE(MAX(ordinal), -1)"
                + " FROM public.qa_citation WHERE answer_version_id = ?")
                .setParameter(1, answerVersionId).getSingleResult();
        return value instanceof Number number ? number.intValue() + 1 : 0;
    }

    private Optional<UUID> citationAnswer(UUID citationId) {
        List<?> rows = em.createNativeQuery("SELECT answer_version_id FROM public.qa_citation"
                + " WHERE citation_id = ?").setParameter(1, citationId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object value = rows.getFirst();
        if (value instanceof UUID id) {
            return Optional.of(id);
        }
        return Optional.of(UUID.fromString(String.valueOf(value)));
    }

    private void insertCitation(QaViews.CitationView citation, int ordinal) {
        List<QaViews.LocatorView> locators = QaCitationLocators.sanitize(citation.locators());
        // CAST(? AS jsonb) needs the native statement; ordinal stays inside the locked batch tx.
        em.createNativeQuery("""
                INSERT INTO public.qa_citation (citation_id, answer_version_id, material_id,
                  material_version_id, material_file_id, title_snapshot, file_name_snapshot,
                  course_title_snapshot, locator_snapshot, ordinal)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                """).setParameter(1, citation.citationId())
                .setParameter(2, citation.answerVersionId()).setParameter(3, citation.materialId())
                .setParameter(4, citation.materialVersionId())
                .setParameter(5, citation.materialFileId())
                .setParameter(6, safeText(citation.titleSnapshot()))
                .setParameter(7, safeText(citation.fileNameSnapshot()))
                .setParameter(8, citation.courseTitleSnapshot())
                .setParameter(9, codec.write(locators)).setParameter(10, ordinal)
                .executeUpdate();
    }

    private static String safeText(String value) {
        return value == null ? "" : value;
    }

    void linkCitations(StreamEvents.Delta delta) {
        Objects.requireNonNull(delta, "delta is required");
        Set<UUID> seen = new LinkedHashSet<>();
        int ordinal = 0;
        for (UUID id : delta.citationIds()) {
            if (id == null) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST,
                        "citation id is required");
            }
            if (!seen.add(id)) {
                continue;
            }
            Optional<UUID> answer = citationAnswer(id);
            if (answer.isEmpty() || !delta.answerVersionId().equals(answer.get())) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST,
                        "citation is not stored for this answer");
            }
            em.createNativeQuery("""
                    INSERT INTO public.qa_part_citation (part_id, citation_id, ordinal)
                    VALUES (?, ?, ?)
                    ON CONFLICT (part_id, citation_id) DO NOTHING
                    """).setParameter(1, delta.partId()).setParameter(2, id)
                    .setParameter(3, ordinal++).executeUpdate();
        }
    }

    void appendPartDelta(UUID answerVersionId, UUID partId, String kind, String markdownAppend) {
        AnswerPartEntity existing = em.find(AnswerPartEntity.class, partId);
        if (existing != null) {
            if (!existing.answerVersionId().equals(answerVersionId)
                    || !existing.kind().equals(kind)) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST,
                        "answer part identity or kind conflicts with the committed part");
            }
            existing.append(markdownAppend);
            em.flush();
            return;
        }
        Integer maxOrdinal = em.createQuery("SELECT MAX(p.ordinal) FROM AnswerPartEntity p"
                + " WHERE p.answerVersionId = :answerVersionId", Integer.class)
                .setParameter("answerVersionId", answerVersionId)
                .getSingleResult();
        int ordinal = maxOrdinal == null ? 0 : maxOrdinal + 1;
        em.persist(new AnswerPartEntity(partId, answerVersionId, ordinal, kind, markdownAppend));
        em.flush();
    }

    /** Removes only a bounded contiguous expired prefix; sequence numbers are never reused. */
    public int pruneExpiredPrefix(UUID sessionId, Instant cutoff, int maxRows) {
        if (maxRows < 1) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        Long firstRetained = em.createQuery("SELECT MIN(e.seq) FROM StreamEventEntity e"
                + " WHERE e.sessionId = :sessionId AND e.createdAt >= :cutoff", Long.class)
                .setParameter("sessionId", sessionId)
                .setParameter("cutoff", cutoff)
                .getSingleResult();
        var query = em.createQuery("SELECT e FROM StreamEventEntity e WHERE e.sessionId = :sessionId"
                + " AND e.createdAt < :cutoff", StreamEventEntity.class)
                .setParameter("sessionId", sessionId)
                .setParameter("cutoff", cutoff)
                .setMaxResults(maxRows);
        if (firstRetained != null) {
            query = em.createQuery("SELECT e FROM StreamEventEntity e WHERE e.sessionId = :sessionId"
                    + " AND e.createdAt < :cutoff AND e.seq < :firstRetained ORDER BY e.seq",
                    StreamEventEntity.class)
                    .setParameter("sessionId", sessionId)
                    .setParameter("cutoff", cutoff)
                    .setParameter("firstRetained", firstRetained)
                    .setMaxResults(maxRows);
        }
        List<StreamEventEntity> expired = query.getResultList();
        for (StreamEventEntity event : expired) {
            em.remove(event);
        }
        return expired.size();
    }
}
