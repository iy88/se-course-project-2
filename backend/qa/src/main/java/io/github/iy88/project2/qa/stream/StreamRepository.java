package io.github.iy88.project2.qa.stream;

import jakarta.persistence.EntityManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JPA persistence for stream events, batch credentials, and bounded retention cleanup. */
public class StreamRepository {
    private final EntityManager em;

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
        var codec = new StreamPayloadCodec();
        for (var source : sources.sourceSummaries()) {
            if (!sources.answerVersionId().equals(source.answerVersionId())) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST, "citation answer mismatch");
            }
            em.createNativeQuery("""
                    INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id)
                    VALUES (?, ?) ON CONFLICT DO NOTHING
                    """).setParameter(1, source.answerVersionId()).setParameter(2, source.materialVersionId())
                    .executeUpdate();
            em.createNativeQuery("""
                    INSERT INTO public.qa_citation (citation_id, answer_version_id, material_id,
                      material_version_id, material_file_id, title_snapshot, file_name_snapshot,
                      course_title_snapshot, locator_snapshot)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """).setParameter(1, source.citationId()).setParameter(2, source.answerVersionId())
                    .setParameter(3, source.materialId()).setParameter(4, source.materialVersionId())
                    .setParameter(5, source.materialFileId()).setParameter(6, source.titleSnapshot())
                    .setParameter(7, source.fileNameSnapshot()).setParameter(8, source.courseTitleSnapshot())
                    .setParameter(9, codec.write(source.locators())).executeUpdate();
        }
    }

    void linkCitations(StreamEvents.Delta delta) {
        for (UUID id : delta.citationIds()) {
            em.createNativeQuery("""
                    INSERT INTO public.qa_part_citation (part_id, citation_id) VALUES (?, ?)
                    ON CONFLICT (part_id, citation_id) DO NOTHING
                    """).setParameter(1, delta.partId()).setParameter(2, id).executeUpdate();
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
