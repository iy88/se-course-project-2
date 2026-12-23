package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
        Optional<MaterialOpen> findCommitted(UUID eventId);

        MaterialOpenPage readCommitted(String cursor, int limit);
    }

    record SectionKey(UUID courseId, UUID sectionId) { }

    record CourseTitles(Map<UUID, String> courses, Map<SectionKey, String> sections,
            Map<UUID, String> covers) {
        public CourseTitles(Map<UUID, String> courses, Map<SectionKey, String> sections) {
            this(courses, sections, Map.of());
        }
    }

    interface CourseRecordTitles {
        // Missing results are omitted; an unavailable dependency must fail the batch.
        CourseTitles readCurrentTitles(UUID viewerAccountId, List<UUID> courseIds, List<SectionKey> sections);
    }

    interface PublishedSections {
        /** Checks a logical section ID against the current published content. */
        boolean isPublished(UUID sectionId);
    }

    interface MaterialRecordTitles {
        Map<UUID, String> readCurrentTitles(UUID viewerAccountId, List<UUID> materialIds);
    }

    interface CourseCounts {
        Counts getCourseCounts(List<UUID> courseIds);
    }
}
