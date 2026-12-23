package io.github.iy88.project2.material.extraction;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialExtractionBlockImageRepository {
    private final EntityManager em;

    public MaterialExtractionBlockImageRepository(EntityManager em) {
        this.em = em;
    }

    public void persist(MaterialExtractionBlockImageEntity entity) {
        em.persist(entity);
    }

    public List<MaterialExtractionBlockImageEntity> byExtraction(UUID extractionId) {
        return em.createQuery("""
                FROM MaterialExtractionBlockImageEntity r
                WHERE r.extractionId = :extractionId
                ORDER BY r.blockId, r.ordinal, r.id
                """, MaterialExtractionBlockImageEntity.class)
                .setParameter("extractionId", extractionId)
                .getResultList();
    }

    public void deleteByExtraction(UUID extractionId) {
        em.createQuery("DELETE FROM MaterialExtractionBlockImageEntity r WHERE r.extractionId = :extractionId")
                .setParameter("extractionId", extractionId)
                .executeUpdate();
    }
}
