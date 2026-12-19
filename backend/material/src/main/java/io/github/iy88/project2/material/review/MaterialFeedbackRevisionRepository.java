package io.github.iy88.project2.material.review;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialFeedbackRevisionRepository {
    private final EntityManager em;

    public MaterialFeedbackRevisionRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialFeedbackRevisionEntity> byCandidate(UUID candidateVersionId) {
        return Optional.ofNullable(em.find(MaterialFeedbackRevisionEntity.class, candidateVersionId));
    }

    /** Latest successfully submitted candidate for one feedback and material pair. */
    public Optional<MaterialFeedbackRevisionEntity> latest(UUID feedbackId, UUID materialId) {
        return em.createQuery("""
                FROM MaterialFeedbackRevisionEntity r
                WHERE r.feedbackId = :feedbackId AND r.materialId = :materialId
                ORDER BY r.submissionOrder DESC
                """, MaterialFeedbackRevisionEntity.class)
                .setParameter("feedbackId", feedbackId)
                .setParameter("materialId", materialId)
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    public int nextSubmissionOrder(UUID feedbackId, UUID materialId) {
        Integer current = em.createQuery("""
                SELECT MAX(r.submissionOrder) FROM MaterialFeedbackRevisionEntity r
                WHERE r.feedbackId = :feedbackId AND r.materialId = :materialId
                """, Integer.class)
                .setParameter("feedbackId", feedbackId)
                .setParameter("materialId", materialId)
                .getSingleResult();
        return current == null ? 1 : current + 1;
    }

    public void persist(MaterialFeedbackRevisionEntity entity) {
        em.persist(entity);
    }

    public void remove(MaterialFeedbackRevisionEntity entity) {
        em.remove(em.contains(entity) ? entity : em.merge(entity));
    }
}
