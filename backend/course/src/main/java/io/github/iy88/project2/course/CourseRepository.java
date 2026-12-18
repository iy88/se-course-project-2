package io.github.iy88.project2.course;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** JPA access for the V8 course tables. Business rules stay in the services. */
@Repository
class CourseRepository {
    @PersistenceContext
    private EntityManager em;

    void persist(Object entity) {
        em.persist(entity);
    }

    void remove(Object entity) {
        em.remove(entity);
    }

    void flush() {
        em.flush();
    }

    void clear() {
        em.clear();
    }

    Optional<CourseEntity> course(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(CourseEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    Map<UUID, String> courseNames(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        for (Object[] row : em.createQuery("SELECT c.id, c.name FROM CourseEntity c WHERE c.id IN :ids",
                Object[].class).setParameter("ids", ids).getResultList()) {
            names.put((UUID) row[0], (String) row[1]);
        }
        return names;
    }

    Optional<CourseContentEntity> content(UUID id) {
        return Optional.ofNullable(em.find(CourseContentEntity.class, id));
    }

    Optional<CourseContentEntity> draftContent(UUID courseId) {
        return em.createQuery("""
                FROM CourseContentEntity c WHERE c.courseId = :courseId AND c.kind = 'DRAFT'
                """, CourseContentEntity.class).setParameter("courseId", courseId)
                .getResultList().stream().findFirst();
    }

    List<CourseContentEntity> contents(UUID courseId) {
        return em.createQuery("""
                FROM CourseContentEntity c WHERE c.courseId = :courseId ORDER BY c.createdAt, c.id
                """, CourseContentEntity.class).setParameter("courseId", courseId).getResultList();
    }

    List<CourseChapterEntity> chapters(UUID contentId) {
        return em.createQuery("""
                FROM CourseChapterEntity c WHERE c.contentId = :contentId ORDER BY c.seq, c.chapterId
                """, CourseChapterEntity.class).setParameter("contentId", contentId).getResultList();
    }

    List<CourseSectionEntity> sections(UUID contentId) {
        return em.createQuery("""
                FROM CourseSectionEntity s WHERE s.contentId = :contentId ORDER BY s.seq, s.sectionId
                """, CourseSectionEntity.class).setParameter("contentId", contentId).getResultList();
    }

    Optional<CourseSectionEntity> section(UUID contentId, UUID sectionId) {
        return em.createQuery("""
                FROM CourseSectionEntity s WHERE s.contentId = :contentId AND s.sectionId = :sectionId
                """, CourseSectionEntity.class).setParameter("contentId", contentId)
                .setParameter("sectionId", sectionId).getResultList().stream().findFirst();
    }

    List<CourseBindingEntity> bindings(UUID contentId) {
        return em.createQuery("""
                FROM CourseBindingEntity b WHERE b.contentId = :contentId ORDER BY b.createdAt, b.id
                """, CourseBindingEntity.class).setParameter("contentId", contentId).getResultList();
    }

    List<CourseBindingEntity> bindings(UUID contentId, String targetType, UUID targetId) {
        return em.createQuery("""
                FROM CourseBindingEntity b
                WHERE b.contentId = :contentId AND b.targetType = :targetType
                  AND ((:targetId IS NULL AND b.targetId IS NULL) OR b.targetId = :targetId)
                ORDER BY b.createdAt, b.id
                """, CourseBindingEntity.class).setParameter("contentId", contentId)
                .setParameter("targetType", targetType).setParameter("targetId", targetId).getResultList();
    }

    List<CourseSectionReferenceEntity> references(UUID contentId) {
        return em.createQuery("""
                FROM CourseSectionReferenceEntity r WHERE r.contentId = :contentId
                ORDER BY r.sectionId, r.ordinal
                """, CourseSectionReferenceEntity.class).setParameter("contentId", contentId).getResultList();
    }

    List<CourseSectionReferenceEntity> references(UUID contentId, UUID sectionId) {
        return em.createQuery("""
                FROM CourseSectionReferenceEntity r
                WHERE r.contentId = :contentId AND r.sectionId = :sectionId ORDER BY r.ordinal
                """, CourseSectionReferenceEntity.class).setParameter("contentId", contentId)
                .setParameter("sectionId", sectionId).getResultList();
    }

    Optional<CourseSectionReferenceEntity> reference(UUID contentId, UUID sectionId, UUID referenceId) {
        return em.createQuery("""
                FROM CourseSectionReferenceEntity r
                WHERE r.contentId = :contentId AND r.sectionId = :sectionId AND r.referenceId = :referenceId
                """, CourseSectionReferenceEntity.class).setParameter("contentId", contentId)
                .setParameter("sectionId", sectionId).setParameter("referenceId", referenceId)
                .getResultList().stream().findFirst();
    }

    boolean hasSectionReferences(UUID contentId, UUID sectionId) {
        return !references(contentId, sectionId).isEmpty();
    }

    List<CourseContentTagEntity> contentTags(UUID contentId) {
        return em.createQuery("""
                FROM CourseContentTagEntity t WHERE t.contentId = :contentId ORDER BY t.tagId
                """, CourseContentTagEntity.class).setParameter("contentId", contentId).getResultList();
    }

    Optional<CourseCategoryEntity> category(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(CourseCategoryEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    Optional<CourseTagEntity> tag(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(CourseTagEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    List<CourseCategoryEntity> categories(String keyword, boolean activeOnly) {
        var query = new StringBuilder("FROM CourseCategoryEntity c WHERE 1 = 1");
        if (activeOnly) {
            query.append(" AND c.status = 'ACTIVE'");
        }
        if (keyword != null && !keyword.isBlank()) {
            query.append(" AND c.normalizedName LIKE :keyword");
        }
        query.append(" ORDER BY c.sortOrder, c.id");
        var typed = em.createQuery(query.toString(), CourseCategoryEntity.class);
        if (keyword != null && !keyword.isBlank()) {
            typed.setParameter("keyword", "%" + keyword.trim().toLowerCase() + "%");
        }
        return typed.getResultList();
    }

    List<CourseTagEntity> tags(String keyword, boolean activeOnly) {
        var query = new StringBuilder("FROM CourseTagEntity t WHERE 1 = 1");
        if (activeOnly) {
            query.append(" AND t.status = 'ACTIVE'");
        }
        if (keyword != null && !keyword.isBlank()) {
            query.append(" AND t.normalizedName LIKE :keyword");
        }
        query.append(" ORDER BY t.sortOrder, t.id");
        var typed = em.createQuery(query.toString(), CourseTagEntity.class);
        if (keyword != null && !keyword.isBlank()) {
            typed.setParameter("keyword", "%" + keyword.trim().toLowerCase() + "%");
        }
        return typed.getResultList();
    }

    boolean directoryNameExists(String kind, String normalizedName, UUID exceptId) {
        String entity = "category".equals(kind) ? "CourseCategoryEntity" : "CourseTagEntity";
        var query = new StringBuilder("FROM " + entity
                + " d WHERE d.normalizedName = :name AND d.status <> 'DISABLED'");
        if (exceptId != null) {
            query.append(" AND d.id <> :exceptId");
        }
        var typed = em.createQuery(query.toString()).setParameter("name", normalizedName);
        if (exceptId != null) {
            typed.setParameter("exceptId", exceptId);
        }
        return !typed.setMaxResults(1).getResultList().isEmpty();
    }

    Optional<CourseCategoryRenameProposalEntity> categoryRename(UUID contentId, UUID directoryId) {
        return em.createQuery("""
                FROM CourseCategoryRenameProposalEntity p
                WHERE p.contentId = :contentId AND p.directoryId = :directoryId
                """, CourseCategoryRenameProposalEntity.class).setParameter("contentId", contentId)
                .setParameter("directoryId", directoryId).getResultList().stream().findFirst();
    }

    List<CourseCategoryRenameProposalEntity> categoryRenames(UUID contentId) {
        return em.createQuery("""
                FROM CourseCategoryRenameProposalEntity p WHERE p.contentId = :contentId ORDER BY p.directoryId
                """, CourseCategoryRenameProposalEntity.class).setParameter("contentId", contentId).getResultList();
    }

    List<CourseTagRenameProposalEntity> tagRenames(UUID contentId) {
        return em.createQuery("""
                FROM CourseTagRenameProposalEntity p WHERE p.contentId = :contentId ORDER BY p.directoryId
                """, CourseTagRenameProposalEntity.class).setParameter("contentId", contentId).getResultList();
    }

    List<CourseMaintainerEntity> maintainers(UUID courseId) {
        return em.createQuery("""
                FROM CourseMaintainerEntity m WHERE m.courseId = :courseId ORDER BY m.grantedAt, m.accountId
                """, CourseMaintainerEntity.class).setParameter("courseId", courseId).getResultList();
    }

    boolean isMaintainer(UUID courseId, UUID accountId) {
        return !em.createQuery("""
                FROM CourseMaintainerEntity m WHERE m.courseId = :courseId AND m.accountId = :accountId
                """, CourseMaintainerEntity.class).setParameter("courseId", courseId)
                .setParameter("accountId", accountId).setMaxResults(1).getResultList().isEmpty();
    }

    List<CourseMaintainerEntity> maintainersForAccount(UUID accountId) {
        return em.createQuery("""
                FROM CourseMaintainerEntity m WHERE m.accountId = :accountId ORDER BY m.courseId
                """, CourseMaintainerEntity.class).setParameter("accountId", accountId).getResultList();
    }

    List<UUID> openMaintenanceCourseIdsForAccount(UUID accountId) {
        return em.createQuery("""
                SELECT DISTINCT i.courseId FROM CourseMaintenanceItemEntity i
                WHERE i.status = 'OPEN'
                  AND (i.assigneeId = :accountId OR EXISTS (
                        SELECT t.id FROM CourseMaintenanceTransferEntity t
                        WHERE t.itemId = i.id AND t.status = 'PENDING'
                          AND (t.fromAccountId = :accountId OR t.targetAccountId = :accountId)))
                ORDER BY i.courseId
                """, UUID.class).setParameter("accountId", accountId).getResultList();
    }

    boolean identityChangeAffectsCourse(UUID courseId, UUID accountId) {
        if (isMaintainer(courseId, accountId)) {
            return true;
        }
        return !em.createQuery("""
                SELECT i.id FROM CourseMaintenanceItemEntity i
                WHERE i.courseId = :courseId AND i.status = 'OPEN'
                  AND (i.assigneeId = :accountId OR EXISTS (
                        SELECT t.id FROM CourseMaintenanceTransferEntity t
                        WHERE t.itemId = i.id AND t.status = 'PENDING'
                          AND (t.fromAccountId = :accountId OR t.targetAccountId = :accountId)))
                """, UUID.class).setParameter("courseId", courseId).setParameter("accountId", accountId)
                .setMaxResults(1).getResultList().isEmpty();
    }

    List<CourseEntity> maintainedCourses(UUID accountId, String keyword) {
        var query = new StringBuilder("""
                SELECT c FROM CourseEntity c
                WHERE EXISTS (SELECT m.id FROM CourseMaintainerEntity m
                              WHERE m.courseId = c.id AND m.accountId = :accountId)
                """);
        if (keyword != null && !keyword.isBlank()) {
            query.append(" AND lower(c.name) LIKE :keyword");
        }
        query.append(" ORDER BY c.updatedAt DESC, c.id ASC");
        var typed = em.createQuery(query.toString(), CourseEntity.class).setParameter("accountId", accountId);
        if (keyword != null && !keyword.isBlank()) {
            typed.setParameter("keyword", "%" + keyword.trim().toLowerCase() + "%");
        }
        return typed.getResultList();
    }

    Optional<CourseReviewRequestEntity> openRequest(UUID courseId) {
        return em.createQuery("""
                FROM CourseReviewRequestEntity r WHERE r.courseId = :courseId AND r.status = 'OPEN'
                """, CourseReviewRequestEntity.class).setParameter("courseId", courseId)
                .getResultList().stream().findFirst();
    }

    Optional<CourseReviewRequestEntity> request(UUID requestId, boolean lock) {
        return Optional.ofNullable(em.find(CourseReviewRequestEntity.class, requestId,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    List<CourseReviewRequestEntity> reviewQueue(String type, String status, int offset, int size) {
        var query = new StringBuilder("FROM CourseReviewRequestEntity r WHERE 1 = 1");
        if (type != null) {
            query.append(" AND r.type = :type");
        }
        if (status != null) {
            query.append(" AND r.status = :status");
        }
        query.append(" ORDER BY r.submittedAt DESC, r.id DESC");
        var typed = em.createQuery(query.toString(), CourseReviewRequestEntity.class);
        if (type != null) {
            typed.setParameter("type", type);
        }
        if (status != null) {
            typed.setParameter("status", status);
        }
        return typed.setFirstResult(offset).setMaxResults(size).getResultList();
    }

    long reviewQueueCount(String type, String status) {
        var query = new StringBuilder("SELECT count(r) FROM CourseReviewRequestEntity r WHERE 1 = 1");
        if (type != null) {
            query.append(" AND r.type = :type");
        }
        if (status != null) {
            query.append(" AND r.status = :status");
        }
        var typed = em.createQuery(query.toString(), Long.class);
        if (type != null) {
            typed.setParameter("type", type);
        }
        if (status != null) {
            typed.setParameter("status", status);
        }
        return typed.getSingleResult();
    }

    List<CourseReviewRequestEntity> courseRequests(UUID courseId) {
        return em.createQuery("""
                FROM CourseReviewRequestEntity r WHERE r.courseId = :courseId ORDER BY r.submittedAt DESC
                """, CourseReviewRequestEntity.class).setParameter("courseId", courseId).getResultList();
    }

    Optional<CourseSnapshotEntity> snapshot(UUID snapshotId) {
        return Optional.ofNullable(em.find(CourseSnapshotEntity.class, snapshotId));
    }

    Optional<CourseSnapshotEntity> latestSnapshot(UUID courseId) {
        return em.createQuery("""
                FROM CourseSnapshotEntity s WHERE s.courseId = :courseId
                ORDER BY s.takenAt DESC, s.id DESC
                """, CourseSnapshotEntity.class).setParameter("courseId", courseId)
                .setMaxResults(1).getResultList().stream().findFirst();
    }

    List<CourseSnapshotEntity> snapshots(UUID courseId, int offset, int size) {
        return em.createQuery("""
                FROM CourseSnapshotEntity s WHERE s.courseId = :courseId
                ORDER BY s.takenAt DESC, s.id DESC
                """, CourseSnapshotEntity.class).setParameter("courseId", courseId)
                .setFirstResult(offset).setMaxResults(size).getResultList();
    }

    long snapshotCount(UUID courseId) {
        return em.createQuery("""
                SELECT count(s) FROM CourseSnapshotEntity s WHERE s.courseId = :courseId
                """, Long.class).setParameter("courseId", courseId).getSingleResult();
    }

    List<CourseSnapshotBindingEntity> snapshotBindings(UUID snapshotId) {
        return em.createQuery("""
                FROM CourseSnapshotBindingEntity b WHERE b.snapshotId = :snapshotId
                ORDER BY b.targetType, b.targetId, b.materialId
                """, CourseSnapshotBindingEntity.class).setParameter("snapshotId", snapshotId).getResultList();
    }

    private static final String TEACHER_MAINTENANCE_VISIBILITY = """
            AND (i.assigneeId = :actorId
                 OR (EXISTS (SELECT m.id FROM CourseMaintainerEntity m
                             WHERE m.courseId = i.courseId AND m.accountId = :actorId)
                     AND (i.status = 'CLOSED'
                          OR i.disposition = 'SHARED_POOL'
                          OR EXISTS (SELECT t.id FROM CourseMaintenanceTransferEntity t
                                     WHERE t.itemId = i.id AND t.status = 'PENDING'
                                       AND t.targetAccountId = :actorId))))
            """;

    List<CourseMaintenanceItemEntity> maintenanceItems(String status, String disposition, UUID actorId,
            boolean admin, int offset, int size) {
        var query = new StringBuilder("FROM CourseMaintenanceItemEntity i WHERE i.status = :status");
        if (disposition != null) {
            query.append(" AND i.disposition = :disposition");
        }
        if (!admin) {
            query.append(" ").append(TEACHER_MAINTENANCE_VISIBILITY);
        }
        query.append(" ORDER BY i.createdAt DESC, i.id ASC");
        var typed = em.createQuery(query.toString(), CourseMaintenanceItemEntity.class)
                .setParameter("status", status);
        if (disposition != null) {
            typed.setParameter("disposition", disposition);
        }
        if (!admin) {
            typed.setParameter("actorId", actorId);
        }
        return typed.setFirstResult(offset).setMaxResults(size).getResultList();
    }

    List<CourseMaintenanceItemEntity> openMaintenanceItemsForCourse(UUID courseId) {
        return em.createQuery("""
                FROM CourseMaintenanceItemEntity i
                WHERE i.courseId = :courseId AND i.status = 'OPEN'
                ORDER BY i.createdAt, i.id
                """, CourseMaintenanceItemEntity.class)
                .setParameter("courseId", courseId)
                .getResultList();
    }

    long maintenanceCount(String status, String disposition, UUID actorId, boolean admin) {
        var query = new StringBuilder("SELECT count(i) FROM CourseMaintenanceItemEntity i WHERE i.status = :status");
        if (disposition != null) {
            query.append(" AND i.disposition = :disposition");
        }
        if (!admin) {
            query.append(" ").append(TEACHER_MAINTENANCE_VISIBILITY);
        }
        var typed = em.createQuery(query.toString(), Long.class).setParameter("status", status);
        if (disposition != null) {
            typed.setParameter("disposition", disposition);
        }
        if (!admin) {
            typed.setParameter("actorId", actorId);
        }
        return typed.getSingleResult();
    }

    void lockMaintenanceCourse(UUID itemId) {
        em.createQuery("""
                FROM CourseEntity c WHERE c.id =
                    (SELECT i.courseId FROM CourseMaintenanceItemEntity i WHERE i.id = :itemId)
                """, CourseEntity.class)
                .setParameter("itemId", itemId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
    }

    Optional<CourseMaintenanceItemEntity> maintenanceItem(UUID itemId, boolean lock) {
        return Optional.ofNullable(em.find(CourseMaintenanceItemEntity.class, itemId,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    Optional<CourseMaintenanceItemEntity> maintenanceItemByRequest(UUID requestId) {
        return em.createQuery("""
                FROM CourseMaintenanceItemEntity i WHERE i.sourceReviewRequestId = :requestId
                """, CourseMaintenanceItemEntity.class).setParameter("requestId", requestId)
                .getResultList().stream().findFirst();
    }

    List<CourseMaintenanceEventEntity> maintenanceEvents(UUID itemId) {
        return em.createQuery("""
                FROM CourseMaintenanceEventEntity e WHERE e.itemId = :itemId ORDER BY e.seq
                """, CourseMaintenanceEventEntity.class).setParameter("itemId", itemId).getResultList();
    }

    int nextMaintenanceSeq(UUID itemId) {
        Integer max = em.createQuery("""
                SELECT max(e.seq) FROM CourseMaintenanceEventEntity e WHERE e.itemId = :itemId
                """, Integer.class).setParameter("itemId", itemId).getSingleResult();
        return max == null ? 1 : max + 1;
    }

    Optional<CourseMaintenanceTransferEntity> pendingTransfer(UUID itemId) {
        return em.createQuery("""
                FROM CourseMaintenanceTransferEntity t WHERE t.itemId = :itemId AND t.status = 'PENDING'
                """, CourseMaintenanceTransferEntity.class).setParameter("itemId", itemId)
                .getResultList().stream().findFirst();
    }

    Optional<CourseMaintenanceTransferEntity> transfer(UUID transferId) {
        return Optional.ofNullable(em.find(CourseMaintenanceTransferEntity.class, transferId));
    }

    Optional<CourseMaintenanceCommandReceiptEntity> maintenanceCommandReceipt(UUID itemId, UUID actorId,
            String idempotencyKey) {
        return em.createQuery("""
                FROM CourseMaintenanceCommandReceiptEntity r
                WHERE r.itemId = :itemId AND r.actorId = :actorId
                  AND r.idempotencyKey = :idempotencyKey
                """, CourseMaintenanceCommandReceiptEntity.class)
                .setParameter("itemId", itemId).setParameter("actorId", actorId)
                .setParameter("idempotencyKey", idempotencyKey)
                .getResultList().stream().findFirst();
    }

    Optional<CoursePublicationEntity> publication(UUID contentId) {
        return Optional.ofNullable(em.find(CoursePublicationEntity.class, contentId));
    }

    List<CoursePublicationEntity> publications(UUID courseId) {
        return em.createQuery("""
                FROM CoursePublicationEntity p WHERE p.courseId = :courseId
                """, CoursePublicationEntity.class).setParameter("courseId", courseId).getResultList();
    }

    List<CoursePublicationEntity> pendingPublicationsForReceipt(int limit) {
        return em.createQuery("""
                FROM CoursePublicationEntity p WHERE p.status = 'PENDING'
                ORDER BY p.receiptCheckedAt ASC NULLS FIRST, p.createdAt ASC, p.contentId ASC
                """, CoursePublicationEntity.class).setMaxResults(limit).getResultList();
    }

    Optional<CoursePublicationEntity> latestPublication(UUID courseId) {
        return em.createQuery("""
                FROM CoursePublicationEntity p WHERE p.courseId = :courseId
                ORDER BY p.createdAt DESC, p.contentId DESC
                """, CoursePublicationEntity.class).setParameter("courseId", courseId)
                .setMaxResults(1).getResultList().stream().findFirst();
    }

    Optional<CourseReviewRequestEntity> requestByPublicationContent(UUID contentId) {
        return em.createQuery("""
                FROM CourseReviewRequestEntity r WHERE r.publicationContentId = :contentId
                """, CourseReviewRequestEntity.class).setParameter("contentId", contentId)
                .getResultList().stream().findFirst();
    }

    List<CoursePublicRow> publishedCourses() {
        return em.createQuery("""
                SELECT new io.github.iy88.project2.course.CoursePublicRow(
                    c.id, c.currentPublishedContentId, pub.publicationEpoch, c.firstPublishedAt,
                    p.name, p.intro, p.categoryId, p.coverObjectKey)
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                WHERE c.currentPublishedContentId IS NOT NULL
                ORDER BY c.firstPublishedAt DESC, c.id ASC
                """, CoursePublicRow.class).getResultList();
    }

    List<CoursePublicRow> publishedCourses(List<UUID> courseIds) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                SELECT new io.github.iy88.project2.course.CoursePublicRow(
                    c.id, c.currentPublishedContentId, pub.publicationEpoch, c.firstPublishedAt,
                    p.name, p.intro, p.categoryId, p.coverObjectKey)
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                WHERE c.id IN :courseIds
                ORDER BY c.firstPublishedAt DESC, c.id ASC
                """, CoursePublicRow.class).setParameter("courseIds", courseIds).getResultList();
    }

    List<CoursePublicRow> publishedCoursesByMaterials(java.util.Collection<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                SELECT new io.github.iy88.project2.course.CoursePublicRow(
                    c.id, c.currentPublishedContentId, pub.publicationEpoch, c.firstPublishedAt,
                    p.name, p.intro, p.categoryId, p.coverObjectKey)
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                WHERE c.currentPublishedContentId IS NOT NULL
                  AND EXISTS (SELECT b.id FROM CourseBindingEntity b
                              WHERE b.contentId = c.currentPublishedContentId
                                AND b.materialId IN :materialIds)
                ORDER BY c.firstPublishedAt DESC, c.id ASC
                """, CoursePublicRow.class).setParameter("materialIds", materialIds).getResultList();
    }

    java.util.Collection<UUID> contentIdsOf(List<UUID> courseIds) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                SELECT c.currentPublishedContentId FROM CourseEntity c WHERE c.id IN :courseIds
                  AND c.currentPublishedContentId IS NOT NULL
                """, UUID.class).setParameter("courseIds", courseIds).getResultList();
    }

    List<CourseBindingEntity> bindingsForContents(java.util.Collection<UUID> contentIds) {
        if (contentIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM CourseBindingEntity b WHERE b.contentId IN :contentIds ORDER BY b.contentId, b.createdAt, b.id
                """, CourseBindingEntity.class).setParameter("contentIds", contentIds).getResultList();
    }

    List<CourseContentTagEntity> contentTagsForContents(java.util.Collection<UUID> contentIds) {
        if (contentIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM CourseContentTagEntity t WHERE t.contentId IN :contentIds ORDER BY t.contentId, t.tagId
                """, CourseContentTagEntity.class).setParameter("contentIds", contentIds).getResultList();
    }

    List<CourseCategoryEntity> activeCategories() {
        return em.createQuery("""
                FROM CourseCategoryEntity c WHERE c.status = 'ACTIVE' ORDER BY c.sortOrder, c.id
                """, CourseCategoryEntity.class).getResultList();
    }

    List<CourseTagEntity> activeTags() {
        return em.createQuery("""
                FROM CourseTagEntity t WHERE t.status = 'ACTIVE' ORDER BY t.sortOrder, t.id
                """, CourseTagEntity.class).getResultList();
    }

    List<CourseBindingEntity> publishedBindingsForMaterial(UUID materialId) {
        return em.createQuery("""
                SELECT b FROM CourseBindingEntity b, CourseEntity c
                WHERE b.contentId = c.currentPublishedContentId AND b.materialId = :materialId
                ORDER BY c.id, b.id
                """, CourseBindingEntity.class).setParameter("materialId", materialId).getResultList();
    }

    int bumpDraftRevision(UUID courseId, long expectedRevision, Instant now) {
        return em.createQuery("""
                UPDATE CourseEntity c SET c.draftRevision = c.draftRevision + 1,
                    c.rowVersion = c.rowVersion + 1, c.updatedAt = :now
                WHERE c.id = :courseId AND c.draftRevision = :expected
                """).setParameter("courseId", courseId).setParameter("expected", expectedRevision)
                .setParameter("now", now).executeUpdate();
    }

    void updateCourseName(UUID courseId, String name, Instant now) {
        em.createQuery("UPDATE CourseEntity c SET c.name = :name, c.updatedAt = :now WHERE c.id = :courseId")
                .setParameter("name", name).setParameter("now", now).setParameter("courseId", courseId)
                .executeUpdate();
    }

    void offsetChapterSequences(UUID contentId) {
        em.createQuery("UPDATE CourseChapterEntity c SET c.seq = c.seq + 100000 WHERE c.contentId = :contentId")
                .setParameter("contentId", contentId).executeUpdate();
    }

    void offsetSectionSequences(UUID contentId) {
        em.createQuery("UPDATE CourseSectionEntity s SET s.seq = s.seq + 100000 WHERE s.contentId = :contentId")
                .setParameter("contentId", contentId).executeUpdate();
    }

    void deleteReferences(UUID contentId, UUID sectionId) {
        em.createQuery("""
                DELETE FROM CourseSectionReferenceEntity r
                WHERE r.contentId = :contentId AND r.sectionId = :sectionId
                """).setParameter("contentId", contentId).setParameter("sectionId", sectionId).executeUpdate();
    }

    void deleteContentTags(UUID contentId) {
        em.createQuery("""
                DELETE FROM CourseContentTagEntity t WHERE t.contentId = :contentId
                """).setParameter("contentId", contentId).executeUpdate();
    }

    void deleteCategoryRenames(UUID contentId) {
        em.createQuery("""
                DELETE FROM CourseCategoryRenameProposalEntity p WHERE p.contentId = :contentId
                """).setParameter("contentId", contentId).executeUpdate();
    }

    void deleteTagRenames(UUID contentId) {
        em.createQuery("""
                DELETE FROM CourseTagRenameProposalEntity p WHERE p.contentId = :contentId
                """).setParameter("contentId", contentId).executeUpdate();
    }

    void deleteBindings(UUID contentId) {
        em.createQuery("DELETE FROM CourseBindingEntity b WHERE b.contentId = :contentId")
                .setParameter("contentId", contentId).executeUpdate();
    }
}
