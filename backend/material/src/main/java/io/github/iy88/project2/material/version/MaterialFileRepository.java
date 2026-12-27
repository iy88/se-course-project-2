package io.github.iy88.project2.material.version;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialFileRepository {
    private final EntityManager em;

    public MaterialFileRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialFileEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialFileEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public MaterialFileEntity require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> MaterialFailure.notFound(
                "MATERIAL_FILE_NOT_FOUND", "Material file not found."));
    }

    public void persist(MaterialFileEntity entity) {
        em.persist(entity);
    }

    /** Flushes a replacement marker before inserting the next active file for the same version. */
    public void flush() {
        em.flush();
    }

    public Optional<MaterialFileEntity> active(UUID versionId, boolean lock) {
        return em.createQuery("""
                FROM MaterialFileEntity f
                WHERE f.versionId = :versionId AND f.uploadState IN :states
                """, MaterialFileEntity.class)
                .setParameter("versionId", versionId)
                .setParameter("states", List.of(MaterialUploadState.ISSUED, MaterialUploadState.CONFIRMED,
                        MaterialUploadState.FAILED))
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList().stream().findFirst();
    }

    /** Reads latest activation fields for locked versions, including cached-state changes. */
    public List<MaterialActivationFact> activationFacts(List<UUID> versionIds) {
        return activationFacts(versionIds, false);
    }

    public List<MaterialActivationFact> activeByMaterial(List<UUID> materialIds) {
        return activationFacts(materialIds, true);
    }

    private List<MaterialActivationFact> activationFacts(List<UUID> ids, boolean byMaterial) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String query = """
                SELECT NEW io.github.iy88.project2.material.version.MaterialActivationFact(
                    m.id, m.name, m.sourceRevision, m.restrictNewBinding, m.currentMaintainerId,
                    v.id, v.fileSetFingerprint, f.id, f.objectId, f.mediaType)
                FROM MaterialFileEntity f, MaterialVersionEntity v, MaterialEntity m
                WHERE f.versionId = v.id AND v.materialId = m.id
                  AND %s IN :ids
                  AND v.versionStatus = :available
                  AND f.uploadState = :confirmed
                ORDER BY v.id, f.id
                """.formatted(byMaterial ? "v.materialId" : "v.id");
        return em.createQuery(query, MaterialActivationFact.class)
                .setParameter("ids", ids)
                .setParameter("available", MaterialVersionStatus.AVAILABLE)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .getResultList();
    }

    /** Exact confirmed file identities with an available version and an existing original object. */
    public Map<CitationSource, String> openableCitationFiles(Collection<UUID> versionIds) {
        var rows = em.createQuery("""
                SELECT m.id, v.id, f.id, f.fileName
                FROM MaterialFileEntity f, MaterialVersionEntity v, MaterialEntity m, MaterialObjectEntity o
                WHERE f.versionId = v.id AND v.materialId = m.id AND f.objectId = o.id
                  AND v.id IN :versionIds AND v.versionStatus = :available
                  AND f.uploadState = :confirmed
                """, Object[].class)
                .setParameter("versionIds", versionIds)
                .setParameter("available", MaterialVersionStatus.AVAILABLE)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .getResultList();
        Map<CitationSource, String> names = new HashMap<>();
        for (Object[] row : rows) {
            names.put(new CitationSource((UUID) row[0], (UUID) row[1], (UUID) row[2]), (String) row[3]);
        }
        return Map.copyOf(names);
    }

    public List<MaterialFileEntity> byVersion(UUID versionId) {
        return em.createQuery("""
                FROM MaterialFileEntity f WHERE f.versionId = :versionId ORDER BY f.createdAt
                """, MaterialFileEntity.class)
                .setParameter("versionId", versionId)
                .getResultList();
    }

    /** Confirmed files whose extraction is unfinished but has no extraction record yet. */
    public List<UUID> extractionMissing(int limit) {
        return em.createQuery("""
                SELECT f.versionId FROM MaterialFileEntity f, MaterialVersionEntity v
                WHERE f.versionId = v.id AND f.uploadState = :confirmed AND f.objectId IS NOT NULL
                  AND v.versionStatus IN :statuses AND f.extractionState IN :states
                  AND NOT EXISTS (SELECT e.id FROM MaterialExtractionEntity e
                                  WHERE e.materialVersionId = v.id)
                ORDER BY f.createdAt, f.id
                """, UUID.class)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .setParameter("statuses", List.of(MaterialVersionStatus.EDITING,
                        MaterialVersionStatus.PENDING_REVIEW))
                .setParameter("states", List.of(MaterialExtractionState.WAITING,
                        MaterialExtractionState.RUNNING))
                .setMaxResults(limit)
                .getResultList();
    }

    /**
     * Confirmed logical files a draft editor may bind. Editable and pending candidates stay with
     * their maintainer (or an administrator); published available materials are shared with every
     * approved teacher unless the material restricts new bindings.
     */
    public List<Object[]> picker(UUID accountId, boolean admin, String keyword, int offset, int size) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        var query = em.createQuery("""
                SELECT f, m FROM MaterialFileEntity f, MaterialVersionEntity v, MaterialEntity m
                WHERE f.versionId = v.id AND v.materialId = m.id
                  AND f.uploadState = :confirmed
                  AND v.versionStatus IN :statuses
                  AND m.restrictNewBinding = false
                  AND (:admin = true OR m.currentMaintainerId = :accountId OR v.versionStatus = :available)
                  AND v.versionNo = (SELECT MAX(other.versionNo) FROM MaterialVersionEntity other
                      WHERE other.materialId = m.id
                        AND other.versionStatus IN :statuses
                        AND (:admin = true OR m.currentMaintainerId = :accountId
                             OR other.versionStatus = :available)
                        AND EXISTS (SELECT f2.id FROM MaterialFileEntity f2
                                    WHERE f2.versionId = other.id AND f2.uploadState = :confirmed))
                """ + filter + " ORDER BY m.name, m.id", Object[].class)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .setParameter("statuses", List.of(MaterialVersionStatus.EDITING,
                        MaterialVersionStatus.PENDING_REVIEW, MaterialVersionStatus.AVAILABLE))
                .setParameter("available", MaterialVersionStatus.AVAILABLE)
                .setParameter("admin", admin)
                .setParameter("accountId", accountId);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.setFirstResult(offset).setMaxResults(size).getResultList();
    }

    public long countPicker(UUID accountId, boolean admin, String keyword) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        var query = em.createQuery("""
                SELECT COUNT(f) FROM MaterialFileEntity f, MaterialVersionEntity v, MaterialEntity m
                WHERE f.versionId = v.id AND v.materialId = m.id
                  AND f.uploadState = :confirmed
                  AND v.versionStatus IN :statuses
                  AND m.restrictNewBinding = false
                  AND (:admin = true OR m.currentMaintainerId = :accountId OR v.versionStatus = :available)
                  AND v.versionNo = (SELECT MAX(other.versionNo) FROM MaterialVersionEntity other
                      WHERE other.materialId = m.id
                        AND other.versionStatus IN :statuses
                        AND (:admin = true OR m.currentMaintainerId = :accountId
                             OR other.versionStatus = :available)
                        AND EXISTS (SELECT f2.id FROM MaterialFileEntity f2
                                    WHERE f2.versionId = other.id AND f2.uploadState = :confirmed))
                """ + filter, Long.class)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .setParameter("statuses", List.of(MaterialVersionStatus.EDITING,
                        MaterialVersionStatus.PENDING_REVIEW, MaterialVersionStatus.AVAILABLE))
                .setParameter("available", MaterialVersionStatus.AVAILABLE)
                .setParameter("admin", admin)
                .setParameter("accountId", accountId);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.getSingleResult();
    }
}
