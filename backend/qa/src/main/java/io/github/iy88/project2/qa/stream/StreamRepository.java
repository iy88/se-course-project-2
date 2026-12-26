package io.github.iy88.project2.qa.stream;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.iy88.project2.qa.QaViews;

import jakarta.persistence.EntityManager;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** JPA persistence for stream events, batch credentials, and bounded retention cleanup. */
public class StreamRepository {
    private static final int DELTA_FIELD_COUNT = 3;

    private final EntityManager em;
    private final StreamPayloadCodec codec = new StreamPayloadCodec();

    public StreamRepository(EntityManager em) {
        this.em = em;
    }

    public void addEvent(UUID sessionId, long seq, String eventType, UUID answerVersionId,
            String payloadJson, Instant createdAt) {
        if (sessionId == null || seq <= 0 || eventType == null || eventType.isBlank()
                || payloadJson == null || payloadJson.isBlank() || createdAt == null) {
            throw invalid("stream event is invalid");
        }
        if (StreamEvents.DELTA.equals(eventType)) {
            validateDeltaPayload(answerVersionId, payloadJson);
        }
        em.persist(new StreamEventEntity(sessionId, seq, eventType, answerVersionId, payloadJson,
                createdAt));
    }

    private void validateDeltaPayload(UUID answerVersionId, String payloadJson) {
        JsonNode payload;
        try {
            payload = codec.readTree(payloadJson);
        } catch (RuntimeException failure) {
            throw invalid("delta payload is invalid");
        }
        if (answerVersionId == null || payload == null || !payload.isObject()
                || payload.size() != DELTA_FIELD_COUNT) {
            throw invalid("delta payload is invalid");
        }
        String answer = payload.path("answerVersionId").textValue();
        String channel = payload.path("channel").textValue();
        String text = payload.path("textAppend").textValue();
        if (!answerVersionId.toString().equals(answer) || text == null || text.isEmpty()) {
            throw invalid("delta payload is invalid");
        }
        if (!StreamEvents.CHANNEL_CONTENT.equals(channel)
                && !StreamEvents.CHANNEL_THINKING.equals(channel)) {
            throw invalid("delta channel is invalid");
        }
    }

    private static StreamException invalid(String message) {
        return new StreamException(StreamException.Code.INVALID_REQUEST, message);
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
        if (sources == null) {
            throw invalid("sources payload is required");
        }
        if (sources.answerVersionId() == null) {
            throw invalid("sources answer version is required");
        }
        List<QaViews.CitationView> summaries = sources.sourceSummaries();
        persistCitations(sources.answerVersionId(), summaries);
        String sections = codec.write(sources.sections());
        int written = em.createNativeQuery("""
                UPDATE public.qa_answer_version SET course_evidence = CAST(? AS jsonb)
                WHERE id = ? AND (course_evidence IS NULL OR course_evidence = CAST(? AS jsonb))
                """).setParameter(1, sections)
                .setParameter(2, sources.answerVersionId())
                .setParameter(3, sections).executeUpdate();
        if (written != 1) {
            throw invalid("answer course evidence conflicts with the committed basis");
        }
        // Native upserts keep answer-basis deduplication atomic and current material_id authoritative.
        for (QaViews.CitationView source : summaries) {
            em.createNativeQuery("""
                    INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id,
                      material_id)
                    VALUES (?, ?, ?)
                    ON CONFLICT (answer_version_id, material_version_id) DO UPDATE
                    SET material_id = EXCLUDED.material_id
                    """).setParameter(1, source.answerVersionId())
                    .setParameter(2, source.materialVersionId()).setParameter(3, source.materialId())
                    .executeUpdate();
        }
    }

    /**
     * Inserts metadata for every sent evidence item. Existing rows for the same answer are
     * preserved; new rows retain the citation number assigned in the prompt.
     */
    private void persistCitations(UUID answerVersionId, List<QaViews.CitationView> citations) {
        for (QaViews.CitationView citation : citations) {
            validateCitation(answerVersionId, citation);
        }
        Set<UUID> handled = new LinkedHashSet<>();
        for (QaViews.CitationView citation : citations) {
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
            insertCitation(citation, citation.ordinal() - 1);
        }
    }

    private static void validateCitation(UUID answerVersionId, QaViews.CitationView citation) {
        if (citation.citationId() == null
                || !answerVersionId.equals(citation.answerVersionId())
                || citation.materialId() == null || citation.materialVersionId() == null
                || citation.materialFileId() == null
                || citation.ordinal() == null || citation.ordinal() <= 0) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "citation metadata is invalid");
        }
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

    /** Returns sessions that have at least one expired event, bounded for cleanup scheduling. */
    List<UUID> expiredSessions(Instant cutoff, int limit) {
        if (cutoff == null) {
            throw new IllegalArgumentException("cutoff is required");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return em.createQuery("SELECT DISTINCT e.sessionId FROM StreamEventEntity e"
                + " WHERE e.createdAt < :cutoff AND e.seq ="
                + " (SELECT MIN(x.seq) FROM StreamEventEntity x WHERE x.sessionId = e.sessionId)",
                UUID.class)
                .setParameter("cutoff", cutoff)
                .setMaxResults(limit)
                .getResultList();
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
                + " AND e.createdAt < :cutoff ORDER BY e.seq", StreamEventEntity.class)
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
