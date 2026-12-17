package io.github.iy88.project2.course;

import java.util.UUID;

/** Optional strict account lookup used by durable consumers; unavailable reads must throw. */
public interface CourseAccountEligibility {
    boolean eligibleMaintainerOrUnavailable(UUID accountId);

    boolean administratorOrUnavailable(UUID accountId);
}
