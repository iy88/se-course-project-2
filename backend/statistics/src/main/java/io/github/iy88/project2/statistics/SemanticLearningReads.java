package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class SemanticLearningReads implements SemanticLearningPort {
    private static final int MAX_PAGE_SIZE = 1000;
    private final EntityManager em;
    private final Clock clock;

    public SemanticLearningReads(EntityManager em, Clock clock) {
        this.em = em;
        this.clock = clock;
    }

    @Override
    public List<SectionVisit> readRecentSectionVisits(UUID accountId, VisitCursor cursor, int limit) {
        checkLimit(limit);
        String after = cursor == null ? "" : """
                 AND (v.occurredAt < :occurredAt OR (v.occurredAt = :occurredAt AND v.visitId < :visitId))
                """;
        var query = em.createQuery("""
                FROM LearningVisitEntity v
                WHERE v.accountId = :accountId AND v.sectionId IS NOT NULL AND v.practiceTitle IS NULL
                """ + after + " ORDER BY v.occurredAt DESC, v.visitId DESC", LearningVisitEntity.class)
                .setParameter("accountId", accountId).setMaxResults(limit);
        if (cursor != null) {
            query.setParameter("occurredAt", cursor.occurredAt()).setParameter("visitId", cursor.visitId());
        }
        return query.getResultList().stream()
                .map(visit -> new SectionVisit(visit.courseId(), visit.contentId(), visit.sectionId(), visit.visitId(),
                        visit.occurredAt())).toList();
    }

    @Override
    public Set<UUID> readVisitedCourseIds(UUID accountId, Collection<UUID> candidateIds) {
        if (candidateIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(em.createQuery("""
                SELECT DISTINCT v.courseId FROM LearningVisitEntity v
                WHERE v.accountId = :accountId AND v.courseId IN :candidateIds AND v.practiceTitle IS NULL
                """, UUID.class).setParameter("accountId", accountId).setParameter("candidateIds", candidateIds)
                .getResultList());
    }

    @Override
    public LearnerScanRef openSectionLearnerScan() {
        UUID upperAccountId = em.createQuery("""
                SELECT v.accountId FROM LearningVisitEntity v
                WHERE v.sectionId IS NOT NULL AND v.practiceTitle IS NULL
                ORDER BY v.accountId DESC
                """, UUID.class).setMaxResults(1).getResultList().stream().findFirst().orElse(null);
        return new LearnerScanRef(upperAccountId, clock.instant());
    }

    @Override
    public LearnerAccountPage readSectionLearnerAccounts(LearnerScanRef ref, UUID afterAccountId, int limit) {
        checkLimit(limit);
        if (ref.upperAccountId() == null) {
            return new LearnerAccountPage(List.of(), null, true);
        }
        String after = afterAccountId == null ? "" : " AND v.accountId > :afterAccountId";
        var query = em.createQuery("""
                SELECT DISTINCT v.accountId FROM LearningVisitEntity v
                WHERE v.sectionId IS NOT NULL AND v.practiceTitle IS NULL AND v.accountId <= :upperAccountId
                """ + after + " ORDER BY v.accountId ASC", UUID.class)
                .setParameter("upperAccountId", ref.upperAccountId()).setMaxResults(limit + 1);
        if (afterAccountId != null) {
            query.setParameter("afterAccountId", afterAccountId);
        }
        var rows = query.getResultList();
        if (rows.size() <= limit) {
            return new LearnerAccountPage(List.copyOf(rows), null, true);
        }
        return new LearnerAccountPage(List.copyOf(rows.subList(0, limit)), rows.get(limit - 1), false);
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid semantic learning page size");
        }
    }
}
