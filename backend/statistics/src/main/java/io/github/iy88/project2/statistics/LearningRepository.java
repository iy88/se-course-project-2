package io.github.iy88.project2.statistics;

import java.time.Instant;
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

    long courseVisitsInPeriod(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(v) FROM LearningVisitEntity v WHERE v.countsAsStudent = true"
                + " AND v.occurredAt >= :from AND v.occurredAt < :to", Long.class)
                .setParameter("from", from).setParameter("to", to).getSingleResult();
    }

    long sectionVisitsInPeriod(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(v) FROM LearningVisitEntity v WHERE v.countsAsStudent = true"
                + " AND v.sectionId IS NOT NULL AND v.occurredAt >= :from AND v.occurredAt < :to", Long.class)
                .setParameter("from", from).setParameter("to", to).getSingleResult();
    }

    long activeStudents(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(DISTINCT v.accountId) FROM LearningVisitEntity v"
                + " WHERE v.countsAsStudent = true AND v.occurredAt >= :from AND v.occurredAt < :to", Long.class)
                .setParameter("from", from).setParameter("to", to).getSingleResult();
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

    long materialVisitsInPeriod(Instant from, Instant to) {
        return em.createQuery("SELECT COUNT(m) FROM MaterialOpenEntity m WHERE m.countsAsStudent = true"
                + " AND m.occurredAt >= :from AND m.occurredAt < :to", Long.class)
                .setParameter("from", from).setParameter("to", to).getSingleResult();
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

    List<MaterialOpenEntity> recentMaterialOpens(UUID accountId, Instant from, Instant to, int limit) {
        return em.createQuery("FROM MaterialOpenEntity m WHERE m.accountId = :accountId"
                + " AND m.occurredAt >= :from AND m.occurredAt < :to ORDER BY m.occurredAt DESC", MaterialOpenEntity.class)
                .setParameter("accountId", accountId).setParameter("from", from).setParameter("to", to)
                .setMaxResults(limit).getResultList();
    }

    private static Map<UUID, Long> counts(List<Object[]> rows) {
        Map<UUID, Long> result = new HashMap<>();
        for (Object[] row : rows) {
            result.put((UUID) row[0], (Long) row[1]);
        }
        return result;
    }

    // Asia/Shanghai calendar days need date_trunc AT TIME ZONE, which JPQL cannot express.
    List<Object[]> dailyLearning(Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day,
                       COUNT(DISTINCT account_id) AS students,
                       COUNT(*) AS course_visits,
                       COUNT(*) FILTER (WHERE section_id IS NOT NULL) AS section_visits
                FROM public.learning_visit
                WHERE counts_as_student AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("from", from).setParameter("to", to).getResultList();
    }

    List<Object[]> dailyMaterialVisits(Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS visits
                FROM public.material_open_projection
                WHERE counts_as_student AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("from", from).setParameter("to", to).getResultList();
    }

    List<Object[]> dailyCourseVisits(UUID courseId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS visits
                FROM public.learning_visit
                WHERE counts_as_student AND course_id = :courseId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("courseId", courseId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> dailySectionVisits(UUID sectionId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS visits
                FROM public.learning_visit
                WHERE counts_as_student AND section_id = :sectionId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("sectionId", sectionId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> dailyMaterialVisitsOf(UUID materialId, Instant from, Instant to) {
        return em.createNativeQuery("""
                SELECT (date_trunc('day', occurred_at AT TIME ZONE 'Asia/Shanghai'))::date AS day, COUNT(*) AS visits
                FROM public.material_open_projection
                WHERE counts_as_student AND material_id = :materialId AND occurred_at >= :from AND occurred_at < :to
                GROUP BY 1 ORDER BY 1
                """).setParameter("materialId", materialId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> ownCourseSections(UUID accountId, Instant from, Instant to) {
        return em.createQuery("SELECT v.courseId, v.sectionId, MAX(v.occurredAt) FROM LearningVisitEntity v"
                + " WHERE v.accountId = :accountId AND v.occurredAt >= :from AND v.occurredAt < :to"
                + " GROUP BY v.courseId, v.sectionId", Object[].class)
                .setParameter("accountId", accountId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }

    List<Object[]> ownMaterialOpens(UUID accountId, Instant from, Instant to) {
        return em.createQuery("SELECT m.materialId, m.courseId, m.sectionId, m.source, MAX(m.occurredAt)"
                + " FROM MaterialOpenEntity m WHERE m.accountId = :accountId"
                + " AND m.occurredAt >= :from AND m.occurredAt < :to"
                + " GROUP BY m.materialId, m.courseId, m.sectionId, m.source", Object[].class)
                .setParameter("accountId", accountId).setParameter("from", from).setParameter("to", to)
                .getResultList();
    }
}
