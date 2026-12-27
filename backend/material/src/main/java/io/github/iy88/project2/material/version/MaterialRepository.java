package io.github.iy88.project2.material.version;

import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;

import java.util.Collection;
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
        MaterialEntity material = em.find(MaterialEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE);
        if (material != null && lock) {
            em.refresh(material, LockModeType.PESSIMISTIC_WRITE);
        }
        return Optional.ofNullable(material);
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

    /**
     * Current materials with an AVAILABLE version and a CONFIRMED original object, matching the
     * version and file checks used when opening a material. Callers must still require a current
     * published course binding.
     */
    public List<MaterialEntity> openableByIds(List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                SELECT DISTINCT m FROM MaterialEntity m, MaterialVersionEntity v, MaterialFileEntity f
                WHERE m.id = v.materialId
                  AND v.id = f.versionId
                  AND m.id IN :ids
                  AND v.versionStatus = :available
                  AND f.uploadState = :confirmed
                  AND f.objectId IS NOT NULL
                ORDER BY m.id
                """, MaterialEntity.class)
                .setParameter("ids", ids)
                .setParameter("available", MaterialVersionStatus.AVAILABLE)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .getResultList();
    }

    /** Locks every requested material in stable id order. */
    public List<MaterialEntity> lockByIds(List<UUID> ids) {
        return lockByIds(ids, LockModeType.PESSIMISTIC_WRITE);
    }

    /** Resolve history parents and lock their union with current evidence in database UUID order. */
    public void lockSourceParents(Collection<UUID> history, List<UUID> current) {
        em.createQuery("""
                FROM MaterialEntity m
                WHERE m.id IN :current OR m.id IN (
                    SELECT v.materialId FROM MaterialVersionEntity v WHERE v.id IN :history)
                ORDER BY m.id
                """, MaterialEntity.class)
                .setParameter("current", current).setParameter("history", history)
                .setLockMode(LockModeType.PESSIMISTIC_READ).getResultList();
    }

    public List<MaterialEntity> lockForRead(List<UUID> ids) {
        return lockByIds(ids, LockModeType.PESSIMISTIC_READ);
    }

    private List<MaterialEntity> lockByIds(List<UUID> ids, LockModeType mode) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM MaterialEntity m
                WHERE m.id IN :ids
                ORDER BY m.id
                """, MaterialEntity.class)
                .setParameter("ids", ids)
                .setLockMode(mode)
                .getResultList();
    }

    /** Reloads rows already locked by {@link #lockByIds(List)} so stale managed state is not reused. */
    public void refreshLocked(List<MaterialEntity> locked) {
        for (MaterialEntity material : locked) {
            em.refresh(material, LockModeType.PESSIMISTIC_WRITE);
        }
    }
}
