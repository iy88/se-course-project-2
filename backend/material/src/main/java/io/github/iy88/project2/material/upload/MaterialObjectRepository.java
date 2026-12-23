package io.github.iy88.project2.material.upload;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialObjectRepository {
    private final EntityManager em;

    public MaterialObjectRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialObjectEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialObjectEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public void persist(MaterialObjectEntity entity) {
        em.persist(entity);
    }

    /** Includes unfinished deletes and staging leases whose cleanup is due. */
    public List<MaterialObjectEntity> cleanupPending(Instant now, Instant staleBefore, int limit) {
        return em.createQuery("""
                FROM MaterialObjectEntity o
                WHERE o.objectStatus IN ('CLEANUP_PENDING', 'CLEANUP_CLAIMED')
                    OR (o.objectStatus = 'STAGED' AND o.stageExpiresAt <= :now
                        AND NOT EXISTS (SELECT e.id FROM MaterialExtractionEntity e
                            WHERE e.id = o.stagedExtractionId AND e.extractionStatus =
                                io.github.iy88.project2.material.kernel.MaterialExtractionState.RUNNING
                              AND COALESCE(e.leaseHeartbeatAt, e.startedAt) > :staleBefore))
                    OR (o.objectStatus = 'DELETED' AND o.derivedPutPending = true AND o.deleteRetryAt <= :now)
                ORDER BY CASE o.objectStatus WHEN 'STAGED' THEN o.stageExpiresAt
                    WHEN 'DELETED' THEN o.deleteRetryAt ELSE o.createdAt END, o.id
                """, MaterialObjectEntity.class)
                .setParameter("now", now)
                .setParameter("staleBefore", staleBefore)
                .setMaxResults(limit)
                .getResultList();
    }
}
