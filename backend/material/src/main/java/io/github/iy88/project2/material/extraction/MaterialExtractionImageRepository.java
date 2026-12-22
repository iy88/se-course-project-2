package io.github.iy88.project2.material.extraction;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialExtractionImageRepository {
    private final EntityManager em;

    public MaterialExtractionImageRepository(EntityManager em) {
        this.em = em;
    }

    public void persist(MaterialExtractionImageEntity entity) {
        em.persist(entity);
    }

    public List<MaterialExtractionImageEntity> byExtraction(UUID extractionId) {
        return em.createQuery("""
                FROM MaterialExtractionImageEntity i
                WHERE i.extractionId = :extractionId
                ORDER BY i.imageOrdinal, i.id
                """, MaterialExtractionImageEntity.class)
                .setParameter("extractionId", extractionId)
                .getResultList();
    }

    public List<MaterialExtractionImageEntity> byExtractionAndUnit(UUID extractionId, UUID fileId,
            String unitType, String unitRef) {
        return em.createQuery("""
                FROM MaterialExtractionImageEntity i
                WHERE i.extractionId = :extractionId AND i.fileId = :fileId
                  AND i.unitType = :unitType AND i.unitRef = :unitRef
                ORDER BY i.imageOrdinal, i.id
                """, MaterialExtractionImageEntity.class)
                .setParameter("extractionId", extractionId)
                .setParameter("fileId", fileId)
                .setParameter("unitType", unitType)
                .setParameter("unitRef", unitRef)
                .getResultList();
    }

    public List<MaterialExtractionImageEntity> byExtractionAndFileAndRef(UUID extractionId, UUID fileId,
            String unitRef) {
        return em.createQuery("""
                FROM MaterialExtractionImageEntity i
                WHERE i.extractionId = :extractionId AND i.fileId = :fileId AND i.unitRef = :unitRef
                ORDER BY i.imageOrdinal, i.id
                """, MaterialExtractionImageEntity.class)
                .setParameter("extractionId", extractionId)
                .setParameter("fileId", fileId)
                .setParameter("unitRef", unitRef)
                .getResultList();
    }

    public Optional<MaterialExtractionImageEntity> findByDerivedObjectId(UUID objectId) {
        return em.createQuery("""
                FROM MaterialExtractionImageEntity i
                WHERE i.derivedObjectId = :objectId
                ORDER BY i.id
                """, MaterialExtractionImageEntity.class)
                .setParameter("objectId", objectId)
                .getResultList().stream().findFirst();
    }

    public Optional<MaterialExtractionImageEntity> findByExtractionAndDerivedObjectId(UUID extractionId,
            UUID objectId) {
        return em.createQuery("""
                FROM MaterialExtractionImageEntity i
                WHERE i.extractionId = :extractionId AND i.derivedObjectId = :objectId
                ORDER BY i.imageOrdinal, i.id
                """, MaterialExtractionImageEntity.class)
                .setParameter("extractionId", extractionId)
                .setParameter("objectId", objectId)
                .getResultList().stream().findFirst();
    }

    public void deleteByExtraction(UUID extractionId) {
        em.createQuery("DELETE FROM MaterialExtractionImageEntity i WHERE i.extractionId = :extractionId")
                .setParameter("extractionId", extractionId)
                .executeUpdate();
    }
}
