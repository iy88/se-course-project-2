package io.github.iy88.project2.material.takedown;

import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialTakedownStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialTakedownRepository {
    private final EntityManager em;

    public MaterialTakedownRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialTakedownEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialTakedownEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public MaterialTakedownEntity require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> MaterialFailure.notFound(
                "TAKEDOWN_REQUEST_NOT_FOUND", "Takedown request not found."));
    }

    public Optional<MaterialTakedownEntity> open(UUID materialId) {
        return em.createQuery("""
                FROM MaterialTakedownEntity t
                WHERE t.materialId = :materialId AND t.takedownStatus = :status
                """, MaterialTakedownEntity.class)
                .setParameter("materialId", materialId)
                .setParameter("status", MaterialTakedownStatus.OPEN)
                .getResultList().stream().findFirst();
    }

    public List<MaterialTakedownEntity> byMaterial(UUID materialId) {
        return em.createQuery("""
                FROM MaterialTakedownEntity t WHERE t.materialId = :materialId ORDER BY t.createdAt DESC
                """, MaterialTakedownEntity.class)
                .setParameter("materialId", materialId)
                .getResultList();
    }

    public void persist(MaterialTakedownEntity entity) {
        em.persist(entity);
    }
}
