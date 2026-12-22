package io.github.iy88.project2.course;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Read queries for the published course catalog and its snapshot metadata. */
abstract class CourseCatalogRepository {
    @PersistenceContext
    EntityManager em;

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

    List<CoursePublicRow> publishedCoursesByMaterials(Collection<UUID> materialIds) {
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

    List<UUID> publiclyBoundMaterials(Collection<UUID> materialIds) {
        return em.createQuery("""
                SELECT DISTINCT b.materialId
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                JOIN CourseBindingEntity b ON b.contentId = p.id
                WHERE b.targetType = 'SECTION' AND b.materialId IN :materialIds
                """, UUID.class).setParameter("materialIds", materialIds).getResultList();
    }

    boolean isPublishedSection(UUID sectionId) {
        return !em.createQuery("""
                SELECT s.sectionId
                FROM CourseSectionEntity s JOIN CourseEntity c ON c.currentPublishedContentId = s.contentId
                WHERE s.sectionId = :sectionId
                """, UUID.class).setParameter("sectionId", sectionId).setMaxResults(1).getResultList().isEmpty();
    }

    Collection<UUID> contentIdsOf(List<UUID> courseIds) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                SELECT c.currentPublishedContentId FROM CourseEntity c WHERE c.id IN :courseIds
                  AND c.currentPublishedContentId IS NOT NULL
                """, UUID.class).setParameter("courseIds", courseIds).getResultList();
    }

    List<CourseBindingEntity> bindingsForContents(Collection<UUID> contentIds) {
        if (contentIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                FROM CourseBindingEntity b WHERE b.contentId IN :contentIds ORDER BY b.contentId, b.createdAt, b.id
                """, CourseBindingEntity.class).setParameter("contentIds", contentIds).getResultList();
    }

    List<CourseContentTagEntity> contentTagsForContents(Collection<UUID> contentIds) {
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
}
