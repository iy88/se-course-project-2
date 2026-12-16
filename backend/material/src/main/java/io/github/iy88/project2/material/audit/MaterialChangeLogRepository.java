package io.github.iy88.project2.material.audit;

import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialChangeLogRepository {
    private final EntityManager em;

    public MaterialChangeLogRepository(EntityManager em) {
        this.em = em;
    }

    public void persist(MaterialChangeLogEntity entity) {
        em.persist(entity);
    }

    public long count(UUID materialId) {
        return em.createQuery("""
                SELECT COUNT(c) FROM MaterialChangeLogEntity c WHERE c.materialId = :materialId
                """, Long.class)
                .setParameter("materialId", materialId)
                .getSingleResult();
    }
}
