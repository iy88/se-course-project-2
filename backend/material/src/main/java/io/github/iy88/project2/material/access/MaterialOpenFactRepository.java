package io.github.iy88.project2.material.access;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialOpenFactRepository {
    private final EntityManager em;

    public MaterialOpenFactRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialOpenFactEntity> byActorAndVisit(UUID actorId, UUID visitId, boolean lock) {
        return em.createQuery("""
                FROM MaterialOpenFactEntity f WHERE f.actorId = :actorId AND f.visitId = :visitId
                """, MaterialOpenFactEntity.class)
                .setParameter("actorId", actorId)
                .setParameter("visitId", visitId)
                .setLockMode(lock ? jakarta.persistence.LockModeType.PESSIMISTIC_WRITE
                        : jakarta.persistence.LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    public Optional<MaterialOpenFactEntity> byEventId(UUID eventId) {
        return Optional.ofNullable(em.find(MaterialOpenFactEntity.class, eventId));
    }

    public void persist(MaterialOpenFactEntity entity) {
        em.persist(entity);
    }

    /** Committed facts strictly after the cursor, in the stable feed order allocated at commit. */
    public List<MaterialOpenFactEntity> readCommitted(long afterSeq, int limit) {
        return em.createQuery("""
                FROM MaterialOpenFactEntity f
                WHERE f.feedSeq > :afterSeq
                ORDER BY f.feedSeq ASC
                """, MaterialOpenFactEntity.class)
                .setParameter("afterSeq", afterSeq)
                .setMaxResults(limit)
                .getResultList();
    }
}
