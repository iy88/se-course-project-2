package io.github.iy88.project2.feedback;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

/** JPQL reads and writes for the feedback aggregate. */
@Repository
class FeedbackRepository {
    private static final String TIMELINE = " ORDER BY f.updatedAt DESC, f.feedbackId DESC";
    private final EntityManager em;

    FeedbackRepository(EntityManager em) {
        this.em = em;
    }

    Optional<FeedbackEntity> find(UUID feedbackId) {
        return Optional.ofNullable(em.find(FeedbackEntity.class, feedbackId));
    }

    Optional<FeedbackEntity> findForUpdate(UUID feedbackId) {
        return Optional.ofNullable(em.find(FeedbackEntity.class, feedbackId, LockModeType.PESSIMISTIC_WRITE));
    }

    List<FeedbackEntity> findUnrepliedByAssigneeForUpdate(UUID assigneeId) {
        return em.createQuery("FROM FeedbackEntity f WHERE f.assigneeId = :assigneeId"
                + " AND f.stage IN :stages ORDER BY f.feedbackId", FeedbackEntity.class)
                .setParameter("assigneeId", assigneeId)
                .setParameter("stages", List.of(FeedbackStage.PENDING, FeedbackStage.IN_PROGRESS))
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
    }

    List<UUID> findUnrepliedIdsByAssignee(UUID assigneeId) {
        return em.createQuery("SELECT f.feedbackId FROM FeedbackEntity f WHERE f.assigneeId = :assigneeId"
                + " AND f.stage IN :stages ORDER BY f.feedbackId", UUID.class)
                .setParameter("assigneeId", assigneeId)
                .setParameter("stages", List.of(FeedbackStage.PENDING, FeedbackStage.IN_PROGRESS))
                .getResultList();
    }

    Optional<FeedbackEntity> findSubmission(UUID submitterId, String idempotencyKey) {
        return em.createQuery("FROM FeedbackEntity f WHERE f.submitterId = :submitterId"
                + " AND f.submissionIdempotencyKey = :idempotencyKey", FeedbackEntity.class)
                .setParameter("submitterId", submitterId).setParameter("idempotencyKey", idempotencyKey)
                .getResultList().stream().findFirst();
    }

    Optional<FeedbackEntity> findByBusinessKey(UUID submitterId, String evidenceFingerprint, FeedbackType type) {
        return em.createQuery("FROM FeedbackEntity f WHERE f.submitterId = :submitterId"
                + " AND f.evidenceFingerprint = :fingerprint AND f.feedbackType = :feedbackType",
                FeedbackEntity.class).setParameter("submitterId", submitterId)
                .setParameter("fingerprint", evidenceFingerprint).setParameter("feedbackType", type)
                .getResultList().stream().findFirst();
    }

    void add(FeedbackEntity feedback) {
        em.persist(feedback);
        em.flush();
    }

    void addRelatedMaterials(UUID feedbackId, List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        for (FeedbackViews.FeedbackRelatedMaterial material : materials) {
            em.persist(FeedbackRelatedMaterialEntity.of(feedbackId, material.materialId(),
                    material.materialVersionId()));
        }
    }

    List<FeedbackViews.FeedbackRelatedMaterial> relatedMaterials(UUID feedbackId) {
        return em.createQuery("FROM FeedbackRelatedMaterialEntity m WHERE m.feedbackId = :feedbackId"
                + " ORDER BY m.materialId", FeedbackRelatedMaterialEntity.class)
                .setParameter("feedbackId", feedbackId).getResultList().stream()
                .map(FeedbackRelatedMaterialEntity::view).toList();
    }

    void addEvent(FeedbackEventEntity event) {
        em.persist(event);
    }

    List<FeedbackEventEntity> events(UUID feedbackId) {
        return em.createQuery("FROM FeedbackEventEntity e WHERE e.feedbackId = :feedbackId"
                + " ORDER BY e.occurredAt, e.eventId", FeedbackEventEntity.class)
                .setParameter("feedbackId", feedbackId).getResultList();
    }

    long disputeCount(UUID feedbackId) {
        return em.createQuery("SELECT COUNT(e) FROM FeedbackEventEntity e WHERE e.feedbackId = :feedbackId"
                + " AND e.kind = :kind", Long.class).setParameter("feedbackId", feedbackId)
                .setParameter("kind", FeedbackEventEntity.Kind.DISPUTED).getSingleResult();
    }

    void addTransferRequest(FeedbackTransferRequestEntity request) {
        em.persist(request);
    }

    List<FeedbackTransferRequestEntity> openTransferRequests(UUID feedbackId) {
        return em.createQuery("FROM FeedbackTransferRequestEntity r WHERE r.feedbackId = :feedbackId"
                + " AND r.closedAt IS NULL ORDER BY r.requestedAt", FeedbackTransferRequestEntity.class)
                .setParameter("feedbackId", feedbackId).getResultList();
    }

    List<FeedbackTransferRequestEntity> openTransferRequests(Collection<UUID> feedbackIds) {
        if (feedbackIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("FROM FeedbackTransferRequestEntity r WHERE r.feedbackId IN :feedbackIds"
                + " AND r.closedAt IS NULL ORDER BY r.requestedAt", FeedbackTransferRequestEntity.class)
                .setParameter("feedbackIds", feedbackIds).getResultList();
    }

    List<FeedbackEntity> ownPage(UUID submitterId, FeedbackStage stage, long offset, int size) {
        var query = em.createQuery("FROM FeedbackEntity f" + ownFilter(stage) + TIMELINE, FeedbackEntity.class)
                .setParameter("submitterId", submitterId);
        if (stage != null) {
            query.setParameter("stage", stage);
        }
        return query.setFirstResult(Math.toIntExact(offset)).setMaxResults(size).getResultList();
    }

    long ownTotal(UUID submitterId, FeedbackStage stage) {
        var query = em.createQuery("SELECT COUNT(f) FROM FeedbackEntity f" + ownFilter(stage), Long.class)
                .setParameter("submitterId", submitterId);
        if (stage != null) {
            query.setParameter("stage", stage);
        }
        return query.getSingleResult();
    }

    List<FeedbackEntity> inboxPage(UUID assigneeId, FeedbackStage stage, boolean fallbackOnly, long offset, int size) {
        var query = em.createQuery("FROM FeedbackEntity f" + inboxFilter(assigneeId, stage, fallbackOnly) + TIMELINE,
                FeedbackEntity.class).setParameter("stages", inboxStages(stage));
        if (assigneeId != null) {
            query.setParameter("assigneeId", assigneeId);
        }
        return query.setFirstResult(Math.toIntExact(offset)).setMaxResults(size).getResultList();
    }

    long inboxTotal(UUID assigneeId, FeedbackStage stage, boolean fallbackOnly) {
        var query = em.createQuery("SELECT COUNT(f) FROM FeedbackEntity f"
                + inboxFilter(assigneeId, stage, fallbackOnly), Long.class)
                .setParameter("stages", inboxStages(stage));
        if (assigneeId != null) {
            query.setParameter("assigneeId", assigneeId);
        }
        return query.getSingleResult();
    }

    long countSubmitted(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(f) FROM FeedbackEntity f WHERE f.submittedAt >= :from"
                + " AND f.submittedAt < :to", Long.class).setParameter("from", from).setParameter("to", to)
                .getSingleResult();
    }

    long countByStage(Instant from, Instant to, FeedbackStage stage) {
        return em.createQuery("SELECT COUNT(f) FROM FeedbackEntity f WHERE f.submittedAt >= :from"
                + " AND f.submittedAt < :to AND f.stage = :stage", Long.class).setParameter("from", from)
                .setParameter("to", to).setParameter("stage", stage).getSingleResult();
    }

    List<Object[]> replyDurations(Instant from, Instant to) {
        return em.createQuery("SELECT f.concludedAt, f.submittedAt FROM FeedbackEntity f"
                + " WHERE f.concludedAt >= :from AND f.concludedAt < :to", Object[].class)
                .setParameter("from", from).setParameter("to", to).getResultList();
    }

    long countDisputes(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(e) FROM FeedbackEventEntity e WHERE e.kind = :kind"
                + " AND e.occurredAt >= :from AND e.occurredAt < :to", Long.class)
                .setParameter("kind", FeedbackEventEntity.Kind.DISPUTED).setParameter("from", from)
                .setParameter("to", to).getSingleResult();
    }

    long countFallbacks(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(f) FROM FeedbackEntity f WHERE f.submittedAt >= :from"
                + " AND f.submittedAt < :to AND f.assigneeId IS NULL", Long.class).setParameter("from", from)
                .setParameter("to", to).getSingleResult();
    }

    // Asia/Shanghai calendar days need date_trunc AT TIME ZONE, which JPQL cannot express.
    List<Object[]> dailySubmitted(Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', submitted_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS submitted
                FROM public.feedback
                WHERE submitted_at >= :from AND submitted_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("from", from).setParameter("to", to).getResultList();
    }

    List<Object[]> dailyReplied(Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS replied
                FROM public.feedback_event
                WHERE event_type = 'CONCLUDED' AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("from", from).setParameter("to", to).getResultList();
    }

    private static String ownFilter(FeedbackStage stage) {
        return " WHERE f.submitterId = :submitterId" + (stage == null ? "" : " AND f.stage = :stage");
    }

    private static String inboxFilter(UUID assigneeId, FeedbackStage stage, boolean fallbackOnly) {
        String filter = " WHERE f.stage IN :stages";
        if (assigneeId != null) {
            filter += " AND f.assigneeId = :assigneeId";
        }
        if (fallbackOnly) {
            filter += " AND (f.assigneeId IS NULL OR EXISTS (SELECT r FROM FeedbackTransferRequestEntity r"
                    + " WHERE r.feedbackId = f.feedbackId AND r.closedAt IS NULL))";
        }
        return filter;
    }

    private static List<FeedbackStage> inboxStages(FeedbackStage stage) {
        if (stage == null) {
            return List.of(FeedbackStage.PENDING, FeedbackStage.IN_PROGRESS);
        }
        return List.of(stage);
    }
}
