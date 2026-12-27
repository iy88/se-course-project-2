package io.github.iy88.project2.material.version;

import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.PageQuery;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialVersionRepository {
    private final EntityManager em;

    public MaterialVersionRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialVersionEntity> find(UUID id, boolean lock) {
        MaterialVersionEntity version = em.find(MaterialVersionEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE);
        if (version != null && lock) {
            em.refresh(version, LockModeType.PESSIMISTIC_WRITE);
        }
        return Optional.ofNullable(version);
    }

    public MaterialVersionEntity require(UUID id, boolean lock) {
        return find(id, lock).orElseThrow(() -> MaterialFailure.notFound(
                "MATERIAL_VERSION_NOT_FOUND", "Material version not found."));
    }

    /** Reads the material key without loading a managed version before its lock is taken. */
    public UUID materialIdOf(UUID versionId) {
        return em.createQuery("""
                SELECT v.materialId FROM MaterialVersionEntity v WHERE v.id = :versionId
                """, UUID.class)
                .setParameter("versionId", versionId)
                .getResultList().stream().findFirst()
                .orElseThrow(() -> MaterialFailure.notFound(
                        "MATERIAL_VERSION_NOT_FOUND", "Material version not found."));
    }

    public record SourceState(UUID versionId, UUID materialId, MaterialVersionStatus versionStatus, UUID objectId) { }

    /** Read fresh fields even if the persistence context was populated before the shared locks. */
    public List<SourceState> sourceStates(Collection<UUID> versionIds) {
        return em.createQuery("""
                SELECT v.id, m.id, v.versionStatus, f.objectId
                FROM MaterialVersionEntity v JOIN MaterialEntity m ON m.id = v.materialId
                LEFT JOIN MaterialFileEntity f ON f.versionId = v.id AND f.uploadState = :confirmed
                WHERE v.id IN :ids
                """, SourceState.class)
                .setParameter("confirmed", MaterialUploadState.CONFIRMED)
                .setParameter("ids", versionIds).getResultList();
    }

    /** The caller holds all parent locks. Recheck mutable state through scalar projections after locking. */
    public void lockHistoryForRead(Collection<UUID> versionIds) {
        em.createQuery("""
                FROM MaterialVersionEntity v WHERE v.id IN :ids ORDER BY v.materialId, v.id
                """, MaterialVersionEntity.class).setParameter("ids", versionIds)
                .setLockMode(LockModeType.PESSIMISTIC_READ).getResultList();
    }

    /** Pending approved candidate keys only, so receipt recovery locks fresh managed entities. */
    public List<UUID> pendingApprovedVersionIds() {
        return em.createQuery("""
                SELECT v.id FROM MaterialVersionEntity v
                WHERE v.versionStatus = :status
                ORDER BY v.id
                """, UUID.class)
                .setParameter("status", MaterialVersionStatus.APPROVED_PENDING_PUBLICATION)
                .getResultList();
    }

    public void flush() {
        em.flush();
    }

    public void persist(MaterialVersionEntity entity) {
        em.persist(entity);
    }

    public List<MaterialVersionEntity> byMaterial(UUID materialId) {
        return em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId = :materialId
                ORDER BY v.versionNo DESC
                """, MaterialVersionEntity.class)
                .setParameter("materialId", materialId)
                .getResultList();
    }

    public Optional<MaterialVersionEntity> available(UUID materialId, boolean lock) {
        List<MaterialVersionEntity> rows = em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId = :materialId AND v.versionStatus = :status
                """, MaterialVersionEntity.class)
                .setParameter("materialId", materialId)
                .setParameter("status", MaterialVersionStatus.AVAILABLE)
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList();
        if (lock) {
            rows.forEach(row -> em.refresh(row, LockModeType.PESSIMISTIC_WRITE));
        }
        return rows.stream().findFirst();
    }

    public Optional<MaterialVersionEntity> candidate(UUID materialId, boolean lock) {
        List<MaterialVersionEntity> rows = em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId = :materialId
                  AND v.versionStatus IN :statuses
                """, MaterialVersionEntity.class)
                .setParameter("materialId", materialId)
                .setParameter("statuses", List.of(MaterialVersionStatus.PENDING_REVIEW,
                        MaterialVersionStatus.APPROVED_PENDING_PUBLICATION,
                        MaterialVersionStatus.PUBLICATION_FAILED))
                .setLockMode(lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE)
                .getResultList();
        if (lock) {
            rows.forEach(row -> em.refresh(row, LockModeType.PESSIMISTIC_WRITE));
        }
        return rows.stream().findFirst();
    }

    public Optional<MaterialVersionEntity> editing(UUID materialId) {
        return em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId = :materialId AND v.versionStatus = :status
                ORDER BY v.versionNo DESC
                """, MaterialVersionEntity.class)
                .setParameter("materialId", materialId)
                .setParameter("status", MaterialVersionStatus.EDITING)
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    public int nextVersionNo(UUID materialId) {
        Integer current = em.createQuery("""
                SELECT MAX(v.versionNo) FROM MaterialVersionEntity v WHERE v.materialId = :materialId
                """, Integer.class)
                .setParameter("materialId", materialId)
                .getSingleResult();
        return current == null ? 1 : current + 1;
    }

    public List<MaterialVersionEntity> availableByMaterialIds(List<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId IN :materialIds AND v.versionStatus = :status
                """, MaterialVersionEntity.class)
                .setParameter("materialIds", materialIds)
                .setParameter("status", MaterialVersionStatus.AVAILABLE)
                .getResultList();
    }

    /** Locks current available versions in version id order. */
    public List<MaterialVersionEntity> lockAvailableByMaterialIds(List<UUID> materialIds) {
        return lockAvailableByMaterialIds(materialIds, LockModeType.PESSIMISTIC_WRITE);
    }

    public List<MaterialVersionEntity> lockAvailableForRead(List<UUID> materialIds) {
        return lockAvailableByMaterialIds(materialIds, LockModeType.PESSIMISTIC_READ);
    }

    private List<MaterialVersionEntity> lockAvailableByMaterialIds(List<UUID> materialIds, LockModeType mode) {
        if (materialIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM MaterialVersionEntity v
                WHERE v.materialId IN :materialIds AND v.versionStatus = :status
                ORDER BY v.id
                """, MaterialVersionEntity.class)
                .setParameter("materialIds", materialIds)
                .setParameter("status", MaterialVersionStatus.AVAILABLE)
                .setLockMode(mode)
                .getResultList();
    }

    /** Latest version of each material visible to the caller, optionally filtered by its status. */
    public List<Object[]> latestManaged(UUID accountId, boolean admin, String keyword, MaterialVersionStatus status,
            PageQuery page) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        List<MaterialVersionStatus> statuses = status == null ? List.of(MaterialVersionStatus.values())
                : List.of(status);
        String jpql = """
                SELECT v, m FROM MaterialVersionEntity v, MaterialEntity m
                WHERE m.id = v.materialId
                  AND (:admin = true OR m.currentMaintainerId = :accountId)
                  AND v.versionStatus IN :statuses
                  AND v.versionNo = (SELECT MAX(other.versionNo) FROM MaterialVersionEntity other
                                     WHERE other.materialId = m.id)
                """ + filter + " ORDER BY m.id";
        var query = em.createQuery(jpql, Object[].class)
                .setParameter("admin", admin)
                .setParameter("accountId", accountId)
                .setParameter("statuses", statuses);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.setFirstResult(page.offset()).setMaxResults(page.size()).getResultList();
    }

    public long countManaged(UUID accountId, boolean admin, String keyword, MaterialVersionStatus status) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        List<MaterialVersionStatus> statuses = status == null ? List.of(MaterialVersionStatus.values())
                : List.of(status);
        String jpql = """
                SELECT COUNT(v) FROM MaterialVersionEntity v, MaterialEntity m
                WHERE m.id = v.materialId
                  AND (:admin = true OR m.currentMaintainerId = :accountId)
                  AND v.versionStatus IN :statuses
                  AND v.versionNo = (SELECT MAX(other.versionNo) FROM MaterialVersionEntity other
                                     WHERE other.materialId = m.id)
                """ + filter;
        var query = em.createQuery(jpql, Long.class)
                .setParameter("admin", admin)
                .setParameter("accountId", accountId)
                .setParameter("statuses", statuses);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.getSingleResult();
    }

    /** Candidate versions for the administrator review queue. */
    public List<Object[]> reviewQueue(String keyword, MaterialVersionStatus status, PageQuery page) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        List<MaterialVersionStatus> statuses = status == null
                ? List.of(MaterialVersionStatus.PENDING_REVIEW, MaterialVersionStatus.APPROVED_PENDING_PUBLICATION)
                : List.of(status);
        String jpql = """
                SELECT v, m FROM MaterialVersionEntity v, MaterialEntity m
                WHERE m.id = v.materialId AND v.versionStatus IN :statuses
                """ + filter + " ORDER BY v.submittedAt, v.id";
        var query = em.createQuery(jpql, Object[].class)
                .setParameter("statuses", statuses);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.setFirstResult(page.offset()).setMaxResults(page.size()).getResultList();
    }

    public long countReviewQueue(String keyword, MaterialVersionStatus status) {
        String filter = keyword == null || keyword.isBlank() ? "" : " AND LOWER(m.name) LIKE :keyword";
        List<MaterialVersionStatus> statuses = status == null
                ? List.of(MaterialVersionStatus.PENDING_REVIEW, MaterialVersionStatus.APPROVED_PENDING_PUBLICATION)
                : List.of(status);
        String jpql = """
                SELECT COUNT(v) FROM MaterialVersionEntity v, MaterialEntity m
                WHERE m.id = v.materialId AND v.versionStatus IN :statuses
                """ + filter;
        var query = em.createQuery(jpql, Long.class)
                .setParameter("statuses", statuses);
        if (!filter.isEmpty()) {
            query.setParameter("keyword", "%" + keyword.toLowerCase() + "%");
        }
        return query.getSingleResult();
    }
}
