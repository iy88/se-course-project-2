package io.github.iy88.project2.material.extraction;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialExtractionBlockRepository {
    private final EntityManager em;

    public MaterialExtractionBlockRepository(EntityManager em) {
        this.em = em;
    }

    public void persist(MaterialExtractionBlockEntity entity) {
        em.persist(entity);
    }

    public void flush() {
        em.flush();
    }

    public List<MaterialExtractionBlockEntity> byExtraction(UUID extractionId) {
        return em.createQuery("""
                FROM MaterialExtractionBlockEntity b
                WHERE b.extractionId = :extractionId
                ORDER BY b.ordinal
                """, MaterialExtractionBlockEntity.class)
                .setParameter("extractionId", extractionId)
                .getResultList();
    }

    public void deleteByExtraction(UUID extractionId) {
        em.createQuery("DELETE FROM MaterialExtractionBlockEntity b WHERE b.extractionId = :extractionId")
                .setParameter("extractionId", extractionId)
                .executeUpdate();
    }
}
