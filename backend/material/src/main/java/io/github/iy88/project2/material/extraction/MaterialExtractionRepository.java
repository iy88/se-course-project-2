package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.hibernate.jpa.SpecHints;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialExtractionRepository {
    private final EntityManager em;

    public MaterialExtractionRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialExtractionEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialExtractionEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    /** A live PUT or publication may still be using the staged object. Never block with its row locked. */
    public boolean tryLockWriter(UUID id, Instant staleBefore) {
        List<MaterialExtractionEntity> locked = em.createQuery("FROM MaterialExtractionEntity e WHERE e.id = :id", MaterialExtractionEntity.class)
                .setParameter("id", id)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .setHint(SpecHints.HINT_SPEC_LOCK_TIMEOUT, -2)
                .getResultList();
        return locked.stream().anyMatch(extraction -> !extraction.leaseLiveAt(staleBefore));
    }

    public Optional<MaterialExtractionEntity> latest(UUID versionId) {
        return em.createQuery("""
                FROM MaterialExtractionEntity e
                WHERE e.materialVersionId = :versionId
                ORDER BY e.attempt DESC
                """, MaterialExtractionEntity.class)
                .setParameter("versionId", versionId)
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    public Optional<MaterialExtractionEntity> attempt(UUID versionId, int attempt) {
        return em.createQuery("""
                FROM MaterialExtractionEntity e
                WHERE e.materialVersionId = :versionId AND e.attempt = :attempt
                """, MaterialExtractionEntity.class)
                .setParameter("versionId", versionId)
                .setParameter("attempt", attempt)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst();
    }

    /** Locks and refreshes one attempt so recovery rechecks the committed claim state. */
    public Optional<MaterialExtractionEntity> attemptLocked(UUID versionId, int attempt) {
        List<MaterialExtractionEntity> rows = em.createQuery("""
                FROM MaterialExtractionEntity e
                WHERE e.materialVersionId = :versionId AND e.attempt = :attempt
                """, MaterialExtractionEntity.class)
                .setParameter("versionId", versionId)
                .setParameter("attempt", attempt)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        rows.forEach(row -> em.refresh(row, LockModeType.PESSIMISTIC_WRITE));
        return rows.stream().findFirst();
    }

    public List<MaterialExtractionEntity> byVersion(UUID versionId) {
        return em.createQuery("""
                FROM MaterialExtractionEntity e WHERE e.materialVersionId = :versionId ORDER BY e.attempt
                """, MaterialExtractionEntity.class)
                .setParameter("versionId", versionId)
                .getResultList();
    }

    public void persist(MaterialExtractionEntity entity) {
        em.persist(entity);
    }

    public List<MaterialExtractionEntity> waiting(Instant now, int limit) {
        return em.createQuery("""
                FROM MaterialExtractionEntity e
                WHERE e.extractionStatus = :status AND e.nextAttemptAt <= :now
                  AND e.attempt = (SELECT MAX(other.attempt) FROM MaterialExtractionEntity other
                                   WHERE other.materialVersionId = e.materialVersionId)
                ORDER BY e.nextAttemptAt, e.createdAt
                """, MaterialExtractionEntity.class)
                .setParameter("status", MaterialExtractionState.WAITING)
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList();
    }

    /** Latest attempts whose wait expired or whose worker claim outlived its lease. */
    public List<MaterialExtractionEntity> recoverable(Instant now, Instant staleBefore, int limit) {
        return em.createQuery("""
                FROM MaterialExtractionEntity e
                WHERE EXISTS (SELECT v.id FROM MaterialVersionEntity v
                              WHERE v.id = e.materialVersionId AND v.versionStatus IN :eligible)
                  AND e.attempt = (SELECT MAX(other.attempt) FROM MaterialExtractionEntity other
                                   WHERE other.materialVersionId = e.materialVersionId)
                  AND ((e.extractionStatus = :waiting AND e.nextAttemptAt <= :now)
                    OR (e.extractionStatus = :running
                        AND (COALESCE(e.leaseHeartbeatAt, e.startedAt) IS NULL
                             OR COALESCE(e.leaseHeartbeatAt, e.startedAt) <= :staleBefore)))
                ORDER BY e.createdAt, e.id
                """, MaterialExtractionEntity.class)
                .setParameter("waiting", MaterialExtractionState.WAITING)
                .setParameter("eligible", List.of(MaterialVersionStatus.EDITING,
                        MaterialVersionStatus.PENDING_REVIEW))
                .setParameter("running", MaterialExtractionState.RUNNING)
                .setParameter("now", now)
                .setParameter("staleBefore", staleBefore)
                .setMaxResults(limit)
                .getResultList();
    }
}
