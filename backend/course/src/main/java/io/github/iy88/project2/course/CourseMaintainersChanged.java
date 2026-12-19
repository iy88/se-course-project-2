package io.github.iy88.project2.course;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * In-process fact emitted after a course maintainer change commits its own relation and history in
 * the surrounding transaction. Consumers re-check their own objects through ports.
 */
public record CourseMaintainersChanged(UUID courseId, UUID actorId, Set<UUID> added, Set<UUID> removed,
        Instant occurredAt) {

    public CourseMaintainersChanged {
        added = added == null ? Set.of() : Set.copyOf(added);
        removed = removed == null ? Set.of() : Set.copyOf(removed);
    }
}
