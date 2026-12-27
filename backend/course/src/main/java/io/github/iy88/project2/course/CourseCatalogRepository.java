package io.github.iy88.project2.course;

import io.github.iy88.project2.core.cache.ProjectionCache;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Read queries for the published course catalog and its snapshot metadata. */
abstract class CourseCatalogRepository {
    @PersistenceContext
    EntityManager em;

    List<PracticeEntity> practices(UUID contentId) {
        return em.createQuery("""
                FROM PracticeEntity p WHERE p.contentId = :content ORDER BY p.sectionId NULLS FIRST
                """, PracticeEntity.class).setParameter("content", contentId).getResultList();
    }

    boolean hasPractice(UUID contentId, UUID sectionId) {
        return !em.createQuery("""
                SELECT p.id FROM PracticeEntity p WHERE p.contentId = :content
                AND p.sectionId IS NOT DISTINCT FROM :section
                """, UUID.class).setParameter("content", contentId)
                .setParameter("section", sectionId).getResultList().isEmpty();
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

    List<UUID> scanPendingFirstPublications(UUID afterCourseId, int limit) {
        String after = afterCourseId == null ? "" : " AND c.id > :afterCourseId";
        var query = em.createQuery("""
                SELECT c.id FROM CourseEntity c
                WHERE c.firstPublishedAt IS NULL AND c.currentPublishedContentId IS NULL
                  AND c.publicationStatus = 'PENDING_PUBLICATION'
                """ + after + " ORDER BY c.id ASC", UUID.class).setMaxResults(limit);
        if (afterCourseId != null) {
            query.setParameter("afterCourseId", afterCourseId);
        }
        return query.getResultList();
    }

    List<CoursePublicRow> scanPublishedCourses(UUID afterCourseId, int limit) {
        String after = afterCourseId == null ? "" : " AND c.id > :afterCourseId";
        var query = em.createQuery("""
                SELECT new io.github.iy88.project2.course.CoursePublicRow(
                    c.id, c.currentPublishedContentId, pub.publicationEpoch, c.firstPublishedAt,
                    p.name, p.intro, p.categoryId, p.coverObjectKey)
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                WHERE c.currentPublishedContentId IS NOT NULL
                """ + after + " ORDER BY c.id ASC", CoursePublicRow.class).setMaxResults(limit);
        if (afterCourseId != null) {
            query.setParameter("afterCourseId", afterCourseId);
        }
        return query.getResultList();
    }

    record OutlineRow(UUID chapterId, String chapterTitle, int chapterSeq, UUID sectionId,
            String sectionTitle, Integer sectionSeq) { }

    List<OutlineRow> outline(UUID contentId) {
        // Keep empty chapters and the original chapter/section tie-breaks without loading any bodies.
        return em.createQuery("""
                SELECT c.chapterId, c.title, c.seq, s.sectionId, s.title, s.seq
                FROM CourseChapterEntity c LEFT JOIN CourseSectionEntity s
                  ON s.contentId = c.contentId AND s.chapterId = c.chapterId
                WHERE c.contentId = :contentId ORDER BY c.seq, c.chapterId, s.seq, s.sectionId
                """, OutlineRow.class).setParameter("contentId", contentId).getResultList();
    }

    List<SemanticCourseCatalog.SectionRow> sectionTitlesForContents(Collection<UUID> contentIds) {
        return em.createQuery("""
                SELECT new io.github.iy88.project2.course.SemanticCourseCatalog$SectionRow(
                    s.contentId, c.chapterId, c.title, s.sectionId, s.title)
                FROM CourseSectionEntity s JOIN CourseChapterEntity c
                  ON c.contentId = s.contentId AND c.chapterId = s.chapterId
                WHERE s.contentId IN :contentIds ORDER BY s.contentId, c.seq, s.seq
                """, SemanticCourseCatalog.SectionRow.class).setParameter("contentIds", contentIds).getResultList();
    }

    List<String> searchCourseTitles(String query, UUID courseId, String afterNodeKey, int limit) {
        return searchTitles("concat('COURSE:', cast(c.id as String))", "", "p.name", query, courseId,
                afterNodeKey, limit);
    }

    List<String> searchSectionTitles(String query, UUID courseId, String afterNodeKey, int limit) {
        return searchTitles("concat('SECTION:', cast(c.id as String), ':', cast(s.sectionId as String))",
                " JOIN CourseSectionEntity s ON s.contentId = p.id", "s.title", query, courseId, afterNodeKey, limit);
    }

    private List<String> searchTitles(String nodeKeyExpression, String additionalJoin, String titleExpression,
            String query, UUID courseId, String afterNodeKey, int limit) {
        // LOCATE compares a literal substring, including any wildcard characters in the query.
        String base = "SELECT " + nodeKeyExpression + " AS nodeKey "
                + "FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId"
                + additionalJoin + " WHERE locate(lower(:query), lower(" + titleExpression + ")) > 0";
        String courseFilter = courseId == null ? "" : " AND c.id = :courseId";
        String after = afterNodeKey == null ? "" : " AND " + nodeKeyExpression + " > :afterNodeKey";
        var search = em.createQuery(base + courseFilter + after + " ORDER BY nodeKey ASC", String.class)
                .setParameter("query", query).setMaxResults(limit);
        if (courseId != null) {
            search.setParameter("courseId", courseId);
        }
        if (afterNodeKey != null) {
            search.setParameter("afterNodeKey", afterNodeKey);
        }
        return search.getResultList();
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

    List<Object[]> publishedBindingRows() {
        // Include unbound courses for the same all-or-nothing scope limit as directory discovery.
        return em.createQuery("""
                SELECT c.id, p.id, b.id, b.targetId, b.materialId
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                LEFT JOIN CourseBindingEntity b ON b.contentId = p.id
                ORDER BY p.id, b.createdAt, b.id
                """, Object[].class).getResultList();
    }

    List<UUID> publiclyBoundMaterials(Collection<UUID> materialIds) {
        return em.createQuery("""
                SELECT DISTINCT b.materialId
                FROM CourseEntity c JOIN CourseContentEntity p ON p.id = c.currentPublishedContentId
                JOIN CoursePublicationEntity pub ON pub.contentId = p.id AND pub.courseId = c.id
                JOIN CourseBindingEntity b ON b.contentId = p.id
                WHERE b.materialId IN :materialIds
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

    static Map<UUID, List<UUID>> publishedTags(CourseRepository repo, ProjectionCache cache,
            List<CoursePublicRow> rows) {
        List<UUID> contents = rows.stream().map(CoursePublicRow::contentId).distinct().toList();
        return cache.load("course-tags", contents, UUID.class, ids -> repo.contentTagsForContents(ids).stream()
                .collect(Collectors.groupingBy(tag -> tag.contentId, Collectors.mapping(tag -> tag.tagId,
                        Collectors.toList()))));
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
