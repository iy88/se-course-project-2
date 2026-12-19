package io.github.iy88.project2.material.upload;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialObjectRepository {
    private final EntityManager em;

    public MaterialObjectRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialObjectEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialObjectEntity.class, id,
                lock ? jakarta.persistence.LockModeType.PESSIMISTIC_WRITE : jakarta.persistence.LockModeType.NONE));
    }

    public void persist(MaterialObjectEntity entity) {
        em.persist(entity);
    }

    /** Objects whose last reference was removed and whose stored bytes still need deletion. */
    public List<MaterialObjectEntity> cleanupPending(int limit) {
        return em.createQuery("""
                FROM MaterialObjectEntity o
                WHERE o.objectStatus = 'CLEANUP_PENDING'
                ORDER BY o.createdAt
                """, MaterialObjectEntity.class)
                .setMaxResults(limit)
                .getResultList();
    }
}
