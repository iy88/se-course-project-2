package io.github.iy88.project2.course;

import io.github.iy88.project2.course.PracticeViews.Summary;
import io.github.iy88.project2.course.PracticeViews.Target;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class PracticeRepository {
    private static final String HISTORY = """
            FROM PracticeAttemptEntity a JOIN PracticeEntity p ON p.id = a.versionId
            JOIN CourseContentEntity c ON c.id = p.contentId
            LEFT JOIN CourseSectionEntity s ON s.contentId = c.id AND s.sectionId = p.sectionId
            WHERE a.accountId = :owner
            """;
    private static final String FAVORITES = """
            FROM PracticeFavoriteEntity f JOIN CourseEntity course ON course.id = f.courseId
            JOIN CourseContentEntity c ON c.id = course.currentPublishedContentId
            JOIN PracticeEntity p ON p.contentId = c.id AND p.sectionId IS NOT DISTINCT FROM f.sectionId
            LEFT JOIN CourseSectionEntity s ON s.contentId = c.id AND s.sectionId = p.sectionId
            WHERE f.accountId = :owner
            """;
    private static final String COURSES = """
            FROM CourseFavoriteEntity f JOIN CourseEntity course ON course.id = f.courseId
            JOIN CourseContentEntity c ON c.id = course.currentPublishedContentId
            WHERE f.accountId = :owner
            """;
    @PersistenceContext
    EntityManager em;

    Optional<PracticeEntity> paper(UUID contentId, UUID sectionId) {
        return em.createQuery("""
                FROM PracticeEntity p WHERE p.contentId = :content
                AND p.sectionId IS NOT DISTINCT FROM :section
                """, PracticeEntity.class).setParameter("content", contentId)
                .setParameter("section", sectionId).getResultList().stream().findFirst();
    }

    Optional<PracticeAttemptEntity> attempt(UUID owner, UUID id) {
        return em.createQuery("""
                FROM PracticeAttemptEntity a WHERE a.accountId = :owner AND a.id = :id
                """, PracticeAttemptEntity.class).setParameter("owner", owner)
                .setParameter("id", id).getResultList().stream().findFirst();
    }

    PracticeEntity version(UUID id) {
        return em.find(PracticeEntity.class, id);
    }

    Optional<PracticeFavoriteEntity> favorite(UUID owner, UUID courseId, UUID sectionId) {
        return em.createQuery("""
                FROM PracticeFavoriteEntity f WHERE f.accountId = :owner AND f.courseId = :course
                AND f.sectionId IS NOT DISTINCT FROM :section
                """, PracticeFavoriteEntity.class).setParameter("owner", owner)
                .setParameter("course", courseId).setParameter("section", sectionId)
                .getResultList().stream().findFirst();
    }

    Optional<CourseFavoriteEntity> savedCourse(UUID owner, UUID courseId) {
        return em.createQuery("""
                FROM CourseFavoriteEntity f WHERE f.accountId = :owner AND f.courseId = :course
                """, CourseFavoriteEntity.class).setParameter("owner", owner)
                .setParameter("course", courseId).getResultList().stream().findFirst();
    }

    PracticeViews.Page list(UUID owner, boolean favorites, int page, int size, UUID courseId) {
        String source = favorites ? FAVORITES : HISTORY;
        String fields = favorites ? "f.savedAt, f.id" : "a.submittedAt, a.id, a.correctCount";
        String order = favorites ? "f.savedAt DESC, f.id DESC" : "a.submittedAt DESC, a.id DESC";
        String filter = courseId == null ? "" : " AND c.courseId = :course";
        var query = em.createQuery("SELECT c.courseId, c.name, s.sectionId, s.title, c.id, c.revision, p, "
                + fields + " " + source + filter + " ORDER BY " + order, Object[].class)
                .setParameter("owner", owner);
        var count = em.createQuery("SELECT count(*) " + source + filter, Long.class).setParameter("owner", owner);
        if (courseId != null) {
            query.setParameter("course", courseId);
            count.setParameter("course", courseId);
        }
        List<Summary> summaries = query.setFirstResult(offset(page, size)).setMaxResults(size)
                .getResultList().stream().map(row -> summary(row, favorites)).toList();
        return new PracticeViews.Page(summaries, page, size, count.getSingleResult());
    }

    private static Summary summary(Object[] row, boolean favorite) {
        var version = (PracticeEntity) row[6];
        var target = new Target((UUID) row[0], (String) row[1], (UUID) row[2], (String) row[3],
                (UUID) row[4], version.id, (long) row[5]);
        return new Summary(target, favorite ? null : (UUID) row[8], (Instant) row[7],
                favorite ? null : (Integer) row[9], PracticeRules.items(version).size());
    }

    PracticeViews.SavedPage courses(UUID owner, int page, int size) {
        var items = em.createQuery("SELECT c.courseId, c.name, c.intro, f.savedAt " + COURSES
                + " ORDER BY f.savedAt DESC, f.id DESC", PracticeViews.SavedCourse.class)
                .setParameter("owner", owner).setFirstResult(offset(page, size)).setMaxResults(size).getResultList();
        long total = em.createQuery("SELECT count(*) " + COURSES, Long.class)
                .setParameter("owner", owner).getSingleResult();
        return new PracticeViews.SavedPage(items, page, size, total);
    }

    private static int offset(int page, int size) {
        return (int) Math.min(Integer.MAX_VALUE, (long) (page - 1) * size);
    }
}
