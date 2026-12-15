package io.github.iy88.project2.material.review;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialReviewRepository {
    private final EntityManager em;

    public MaterialReviewRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialReviewEntity> byVersion(UUID versionId) {
        return em.createQuery("""
                FROM MaterialReviewEntity r WHERE r.versionId = :versionId
                """, MaterialReviewEntity.class)
                .setParameter("versionId", versionId)
                .getResultList().stream().findFirst();
    }

    public void persist(MaterialReviewEntity entity) {
        em.persist(entity);
    }
}
