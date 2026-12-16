package io.github.iy88.project2.material.version;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialRepository {
    private final EntityManager em;

    public MaterialRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public MaterialEntity require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> io.github.iy88.project2.material.kernel.MaterialFailure
                .notFound("MATERIAL_NOT_FOUND", "Material not found."));
    }

    public void persist(MaterialEntity entity) {
        em.persist(entity);
    }

    public List<MaterialEntity> byIds(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return em.createQuery("FROM MaterialEntity m WHERE m.id IN :ids", MaterialEntity.class)
                .setParameter("ids", ids)
                .getResultList();
    }

    /** Locks every requested material in stable id order and refreshes any cached state. */
    public List<MaterialEntity> lockByIds(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<MaterialEntity> locked = em.createQuery("""
                FROM MaterialEntity m
                WHERE m.id IN :ids
                ORDER BY m.id
                """, MaterialEntity.class)
                .setParameter("ids", ids)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
        for (MaterialEntity material : locked) {
            em.refresh(material, LockModeType.PESSIMISTIC_WRITE);
        }
        return locked;
    }
}
