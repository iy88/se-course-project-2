package io.github.iy88.project2.material.extraction;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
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
                ORDER BY e.nextAttemptAt, e.createdAt
                """, MaterialExtractionEntity.class)
                .setParameter("status", io.github.iy88.project2.material.kernel.MaterialExtractionState.WAITING)
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList();
    }
}
