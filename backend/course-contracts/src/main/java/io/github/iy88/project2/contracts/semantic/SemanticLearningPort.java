package io.github.iy88.project2.contracts.semantic;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public interface SemanticLearningPort {
    List<SectionVisit> readRecentSectionVisits(UUID accountId, VisitCursor cursor, int limit);

    Set<UUID> readVisitedCourseIds(UUID accountId, Collection<UUID> candidateIds);

    LearnerScanRef openSectionLearnerScan();

    LearnerAccountPage readSectionLearnerAccounts(LearnerScanRef ref, UUID afterAccountId, int limit);

    record SectionVisit(UUID courseId, UUID contentId, UUID sectionId, UUID visitId, Instant occurredAt) { }

    record VisitCursor(Instant occurredAt, UUID visitId) { }

    record LearnerScanRef(UUID upperAccountId, Instant scanOpenedAt) { }

    record LearnerAccountPage(List<UUID> accountIds, UUID nextAfterAccountId, boolean complete) { }
}
