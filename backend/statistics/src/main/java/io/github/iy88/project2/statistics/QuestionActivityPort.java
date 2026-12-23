package io.github.iy88.project2.statistics;

import java.time.Instant;
import java.util.UUID;

/** Reads the immutable first-ASK fact from QA in the caller's transaction, without message content. */
@FunctionalInterface
public interface QuestionActivityPort {
    QuestionActivity read(UUID eventId);

    record QuestionActivity(UUID eventId, UUID actorId, String actorRoleSnapshot,
            boolean countsAsStudent, UUID sessionId, UUID questionId, UUID questionVersionId,
            UUID courseId, UUID sectionId, UUID materialVersionId, Instant occurredAt) { }
}
