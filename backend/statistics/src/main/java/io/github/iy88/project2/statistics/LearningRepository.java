package io.github.iy88.project2.statistics;

import io.github.iy88.project2.core.time.TrendBucket;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

/** JPQL reads and writes for the learning aggregate tables. */
@Repository
class LearningRepository {
    private final EntityManager em;

    record RecentCourseCandidate(UUID courseId, Instant lastAt) { }

    record RecentBrowsingCandidate(UUID id, Instant lastAt) { }

    LearningRepository(EntityManager em) {
        this.em = em;
    }

    Optional<LearningVisitEntity> findVisit(UUID accountId, UUID visitId) {
        return em.createQuery("FROM LearningVisitEntity v WHERE v.accountId = :accountId AND v.visitId = :visitId",
                LearningVisitEntity.class).setParameter("accountId", accountId).setParameter("visitId", visitId)
                .getResultList().stream().findFirst();
    }

    void insertVisit(LearningVisitEntity visit) {
        em.persist(visit);
        em.flush();
    }

    Map<UUID, Long> courseStudentCounts(Collection<UUID> courseIds) {
        if (courseIds.isEmpty()) {
            return Map.of();
        }
        var rows = em.createQuery("SELECT v.courseId, COUNT(DISTINCT v.accountId) FROM LearningVisitEntity v"
                + " WHERE v.courseId IN :courseIds AND v.countsAsStudent = true GROUP BY v.courseId",
                Object[].class).setParameter("courseIds", courseIds).getResultList();
        return counts(rows);
    }

    long courseStudentCount(UUID courseId) {
        return em.createQuery("SELECT COUNT(DISTINCT v.accountId) FROM LearningVisitEntity v"
                + " WHERE v.courseId = :courseId AND v.countsAsStudent = true", Long.class)
                .setParameter("courseId", courseId).getSingleResult();
    }

    long sectionStudentCount(UUID sectionId) {
        return em.createQuery("SELECT COUNT(DISTINCT v.accountId) FROM LearningVisitEntity v"
                + " WHERE v.sectionId = :sectionId AND v.countsAsStudent = true", Long.class)
                .setParameter("sectionId", sectionId).getSingleResult();
    }

    Map<UUID, Long> sectionStudentCounts(Collection<UUID> sectionIds) {
        if (sectionIds.isEmpty()) {
            return Map.of();
        }
        var rows = em.createQuery("SELECT v.sectionId, COUNT(DISTINCT v.accountId) FROM LearningVisitEntity v"
                + " WHERE v.sectionId IN :sectionIds AND v.countsAsStudent = true GROUP BY v.sectionId",
                Object[].class).setParameter("sectionIds", sectionIds).getResultList();
        return counts(rows);
    }

    long courseVisits(UUID courseId, Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(v) FROM LearningVisitEntity v WHERE v.courseId = :courseId"
                + " AND v.countsAsStudent = true AND v.occurredAt >= :from AND v.occurredAt < :to", Long.class)
                .setParameter("courseId", courseId).setParameter("from", from).setParameter("to", to)
                .getSingleResult();
    }

    long sectionVisits(UUID sectionId, Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(v) FROM LearningVisitEntity v WHERE v.sectionId = :sectionId"
                + " AND v.countsAsStudent = true AND v.occurredAt >= :from AND v.occurredAt < :to", Long.class)
                .setParameter("sectionId", sectionId).setParameter("from", from).setParameter("to", to)
                .getSingleResult();
    }

    void insertMaterialOpen(MaterialOpenEntity fact) {
        em.persist(fact);
    }

    List<UUID> materialOpenEventIds(Collection<UUID> eventIds) {
        return em.createQuery("SELECT m.eventId FROM MaterialOpenEntity m WHERE m.eventId IN :eventIds",
                UUID.class).setParameter("eventIds", eventIds).getResultList();
    }

    MaterialOpenCheckpointEntity lockMaterialOpenCheckpoint() {
        var existing = em.createQuery("FROM MaterialOpenCheckpointEntity c WHERE c.checkpointId = :id",
                MaterialOpenCheckpointEntity.class).setParameter("id", MaterialOpenCheckpointEntity.SINGLETON_ID)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream().findFirst();
        if (existing.isPresent()) {
            return existing.get();
        }
        // Maintenance resets truncate all public tables, including this singleton; create it lazily
        // with a null cursor so the projection restarts together with the reset feed.
        em.createNativeQuery("""
                INSERT INTO public.material_open_projection_checkpoint
                    (checkpoint_id, material_open_feed_cursor, updated_at)
                VALUES (1, NULL, clock_timestamp())
                ON CONFLICT (checkpoint_id) DO NOTHING
                """).executeUpdate();
        return em.createQuery("FROM MaterialOpenCheckpointEntity c WHERE c.checkpointId = :id",
                MaterialOpenCheckpointEntity.class).setParameter("id", MaterialOpenCheckpointEntity.SINGLETON_ID)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResult();
    }

    long materialStudentCount(UUID materialId) {
        return em.createQuery("SELECT COUNT(DISTINCT m.accountId) FROM MaterialOpenEntity m"
                + " WHERE m.materialId = :materialId AND m.countsAsStudent = true", Long.class)
                .setParameter("materialId", materialId).getSingleResult();
    }

    long materialVisits(UUID materialId, Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(m) FROM MaterialOpenEntity m WHERE m.materialId = :materialId"
                + " AND m.countsAsStudent = true AND m.occurredAt >= :from AND m.occurredAt < :to", Long.class)
                .setParameter("materialId", materialId).setParameter("from", from).setParameter("to", to)
                .getSingleResult();
    }

    private static Map<UUID, Long> counts(List<Object[]> rows) {
        Map<UUID, Long> result = new HashMap<>();
        for (Object[] row : rows) {
            result.put((UUID) row[0], (Long) row[1]);
        }
        return result;
    }

    private static String bucket(Instant from, Instant to) {
        return TrendBucket.hourly(from, to)
                ? "floor(extract(epoch FROM (occurred_at - CAST(:from AS timestamptz))) / 3600)"
                : "CAST(occurred_at AT TIME ZONE 'Asia/Shanghai' AS date)";
    }

    // One snapshot for both grains: distinct students cannot be summed across sources or days.
    List<Object[]> learningTotals(Instant from, Instant to) {
        return em.createNativeQuery("""
                WITH activity AS (
                    SELECT account_id, occurred_at, 'course' AS kind, section_id IS NOT NULL AS section_visit
                    FROM public.learning_visit WHERE counts_as_student
                    UNION ALL
                    SELECT account_id, occurred_at, 'material', false
                    FROM public.material_open_projection WHERE counts_as_student
                    UNION ALL
                    SELECT account_id, occurred_at, 'question', false FROM public.student_question_projection
                )
                SELECT %s AS day,
                       COUNT(DISTINCT account_id), COUNT(*) FILTER (WHERE kind = 'course'),
                       COUNT(*) FILTER (WHERE section_visit), COUNT(*) FILTER (WHERE kind = 'material'),
                       COUNT(*) FILTER (WHERE kind = 'question')
                FROM activity WHERE occurred_at >= :from AND occurred_at < :to
                GROUP BY GROUPING SETS ((day), ()) ORDER BY day NULLS FIRST
                """.formatted(bucket(from, to))).setParameter("from", from).setParameter("to", to).getResultList();
    }

    List<Object[]> dailyCourseVisits(UUID courseId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT %s AS day, COUNT(*) AS visits
                FROM public.learning_visit
                WHERE counts_as_student AND course_id = :courseId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """.formatted(bucket(from, to))).setParameter("courseId", courseId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> dailySectionVisits(UUID sectionId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT %s AS day, COUNT(*) AS visits
                FROM public.learning_visit
                WHERE counts_as_student AND section_id = :sectionId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """.formatted(bucket(from, to))).setParameter("sectionId", sectionId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> dailyMaterialVisitsOf(UUID materialId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT %s AS day, COUNT(*) AS visits
                FROM public.material_open_projection
                WHERE counts_as_student AND material_id = :materialId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """.formatted(bucket(from, to))).setParameter("materialId", materialId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    // UNION/keyset grouping of the two fact tables by Shanghai day exceeds JPQL; identifiers stay opaque.
    List<RecentCourseCandidate> recentCourseCandidates(UUID accountId, Instant asOf, Instant afterAt,
            UUID afterCourseId, int limit) {
        var sql = new StringBuilder("""
                SELECT c.course_id, c.max_at
                FROM (
                    SELECT f.course_id, MAX(f.occurred_at) AS max_at
                    FROM (
                        SELECT course_id, occurred_at FROM public.learning_visit
                        WHERE account_id = :accountId AND occurred_at <= :asOf
                        UNION ALL
                        SELECT course_id, occurred_at FROM public.material_open_projection
                        WHERE account_id = :accountId AND course_id IS NOT NULL AND occurred_at <= :asOf
                    ) f
                    GROUP BY f.course_id
                ) c
                """);
        if (afterAt != null) {
            sql.append(" WHERE c.max_at < :afterAt OR (c.max_at = :afterAt AND c.course_id > :afterCourseId)");
        }
        sql.append(" ORDER BY c.max_at DESC, c.course_id ASC LIMIT :limit");
        var query = em.createNativeQuery(sql.toString()).setParameter("accountId", accountId)
                .setParameter("asOf", asOf).setParameter("limit", limit);
        if (afterAt != null) {
            query.setParameter("afterAt", afterAt).setParameter("afterCourseId", afterCourseId);
        }
        List<RecentCourseCandidate> result = new ArrayList<>();
        for (Object rowValue : query.getResultList()) {
            Object[] row = (Object[]) rowValue;
            result.add(new RecentCourseCandidate((UUID) row[0], instant(row[1])));
        }
        return result;
    }

    List<RecentBrowsingCandidate> recentBrowsingCandidates(UUID accountId, Instant dayFrom, Instant dayTo,
            Instant asOf, Instant afterAt, UUID afterId, int limit) {
        var sql = new StringBuilder("""
                SELECT c.course_id, c.max_at
                FROM (
                    SELECT f.course_id, MAX(f.occurred_at) AS max_at
                    FROM (
                        SELECT course_id, occurred_at FROM public.learning_visit
                        WHERE account_id = :accountId AND occurred_at >= :dayFrom AND occurred_at < :dayTo
                          AND occurred_at <= :asOf
                        UNION ALL
                        SELECT course_id, occurred_at FROM public.material_open_projection
                        WHERE account_id = :accountId AND course_id IS NOT NULL
                          AND occurred_at >= :dayFrom AND occurred_at < :dayTo AND occurred_at <= :asOf
                    ) f
                    GROUP BY f.course_id
                ) c
                """);
        if (afterAt != null) {
            sql.append(" WHERE c.max_at < :afterAt OR (c.max_at = :afterAt AND c.course_id > :afterId)");
        }
        sql.append(" ORDER BY c.max_at DESC, c.course_id ASC LIMIT :limit");
        var query = em.createNativeQuery(sql.toString()).setParameter("accountId", accountId)
                .setParameter("dayFrom", dayFrom).setParameter("dayTo", dayTo).setParameter("asOf", asOf)
                .setParameter("limit", limit);
        if (afterAt != null) {
            query.setParameter("afterAt", afterAt).setParameter("afterId", afterId);
        }
        List<RecentBrowsingCandidate> result = new ArrayList<>();
        for (Object rowValue : query.getResultList()) {
            Object[] row = (Object[]) rowValue;
            result.add(new RecentBrowsingCandidate((UUID) row[0], instant(row[1])));
        }
        return result;
    }

    Map<UUID, LearningViews.RecentPractice> recentPractices(UUID accountId, Collection<UUID> courseIds,
            Instant from, Instant to, Instant asOf) {
        List<Object[]> rows = em.createQuery("""
                SELECT v.courseId, v.visitId, v.sectionId, v.practiceTitle, v.occurredAt
                FROM LearningVisitEntity v
                WHERE v.accountId = :accountId AND v.courseId IN :courseIds AND v.practiceTitle IS NOT NULL
                AND v.occurredAt >= :from AND v.occurredAt < :to AND v.occurredAt <= :asOf
                AND NOT EXISTS (SELECT n.eventId FROM LearningVisitEntity n
                    WHERE n.courseId = v.courseId AND n.accountId = v.accountId AND n.practiceTitle IS NOT NULL
                    AND n.occurredAt < :to AND n.occurredAt <= :asOf
                    AND (n.occurredAt > v.occurredAt OR (n.occurredAt = v.occurredAt AND n.visitId > v.visitId)))
                """, Object[].class).setParameter("accountId", accountId).setParameter("courseIds", courseIds)
                .setParameter("from", from).setParameter("to", to).setParameter("asOf", asOf).getResultList();
        Map<UUID, LearningViews.RecentPractice> result = new HashMap<>();
        for (Object[] row : rows) {
            result.put((UUID) row[0], new LearningViews.RecentPractice((UUID) row[1], (UUID) row[2],
                    (String) row[3], (Instant) row[4]));
        }
        return result;
    }

    List<Object[]> recentLearningFacts(UUID accountId, Collection<UUID> courseIds, Instant from, Instant to,
            Instant asOf) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        // Attempts affect course recency but cannot mark a section as read or move its resume time.
        return em.createQuery("""
                SELECT v.courseId, CASE WHEN v.practiceTitle IS NULL THEN v.sectionId ELSE NULL END,
                       MAX(v.occurredAt)
                FROM LearningVisitEntity v
                WHERE v.accountId = :accountId AND v.courseId IN :courseIds
                  AND v.occurredAt >= :from AND v.occurredAt < :to AND v.occurredAt <= :asOf
                GROUP BY v.courseId, CASE WHEN v.practiceTitle IS NULL THEN v.sectionId ELSE NULL END
                """, Object[].class)
                .setParameter("accountId", accountId).setParameter("courseIds", courseIds)
                .setParameter("from", from).setParameter("to", to).setParameter("asOf", asOf)
                .getResultList();
    }

    List<Object[]> recentCourseMaterialFacts(UUID accountId, Collection<UUID> courseIds, Instant from, Instant to,
            Instant asOf) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT m.courseId, m.materialId, m.sectionId, MAX(m.occurredAt)"
                + " FROM MaterialOpenEntity m WHERE m.accountId = :accountId AND m.courseId IN :courseIds"
                + " AND m.occurredAt >= :from AND m.occurredAt < :to AND m.occurredAt <= :asOf"
                + " GROUP BY m.courseId, m.materialId, m.sectionId", Object[].class)
                .setParameter("accountId", accountId).setParameter("courseIds", courseIds)
                .setParameter("from", from).setParameter("to", to).setParameter("asOf", asOf)
                .getResultList();
    }

    List<Object[]> recentBrowsingCourseMaterialFacts(UUID accountId, Collection<UUID> courseIds, Instant from,
            Instant to, Instant asOf) {
        if (courseIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT m.courseId, m.materialId, MAX(m.occurredAt) FROM MaterialOpenEntity m"
                + " WHERE m.accountId = :accountId AND m.courseId IN :courseIds"
                + " AND m.occurredAt >= :from AND m.occurredAt < :to AND m.occurredAt <= :asOf"
                + " GROUP BY m.courseId, m.materialId", Object[].class)
                .setParameter("accountId", accountId).setParameter("courseIds", courseIds)
                .setParameter("from", from).setParameter("to", to).setParameter("asOf", asOf)
                .getResultList();
    }

    private static Instant instant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        throw new IllegalStateException("Unexpected timestamp value.");
    }
}
