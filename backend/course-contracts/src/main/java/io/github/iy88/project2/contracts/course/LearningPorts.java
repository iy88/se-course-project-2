package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface LearningPorts {
    enum MaterialSource { COURSE_PAGE, SECTION_PAGE, REFERENCE, DIRECT_LINK }

    enum ActorRole { STUDENT, TEACHER, ADMIN }

    record MaterialOpen(UUID eventId, UUID visitId, UUID actorId, ActorRole actorRoleSnapshot,
            boolean countsAsStudent, Instant occurredAt, UUID materialId, UUID materialVersionId, UUID fileId,
            MaterialSource source, UUID courseId, UUID contentId, UUID sectionId) { }

    record MaterialOpenPage(List<MaterialOpen> items, String nextCursor) { }

    /**
     * Lightweight Spring wake hint carrying no data. The material producer publishes it inside the
     * fact write transaction only after a new fact is persisted; replays that reuse an existing fact
     * do not publish it. Consumers must listen after commit, then read the committed feed through
     * {@link MaterialOpenFacts} and keep the persisted cursor as the source of truth.
     */
    record MaterialOpenWritten() { }

    record Count(UUID courseId, long studentCount) { }

    record Counts(Instant asOf, List<Count> items) { }

    interface MaterialOpenFacts {
        MaterialOpenPage readCommitted(String cursor, int limit);
    }

    interface CourseCounts {
        Counts getCourseCounts(List<UUID> courseIds);
    }
}
