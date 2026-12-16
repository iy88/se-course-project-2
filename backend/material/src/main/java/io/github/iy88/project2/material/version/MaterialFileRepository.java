package io.github.iy88.project2.material.version;

import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;

import java.util.List;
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

    public List<MaterialFileEntity> confirmedByVersionIds(List<UUID> versionIds) {
        if (versionIds.isEmpty()) {
            return List.of();
        }
        List<MaterialFileEntity> originals = em.createQuery("""
                FROM MaterialFileEntity f
                WHERE f.versionId IN :versionIds AND f.uploadState = :state
                ORDER BY f.id
                """, MaterialFileEntity.class)
                .setParameter("versionIds", versionIds)
                .setParameter("state", MaterialUploadState.CONFIRMED)
                .getResultList();
        originals.forEach(em::refresh);
        return originals;
    }

    public List<MaterialFileEntity> byVersion(UUID versionId) {
        return em.createQuery("""
                FROM MaterialFileEntity f WHERE f.versionId = :versionId ORDER BY f.createdAt
                """, MaterialFileEntity.class)
                .setParameter("versionId", versionId)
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
