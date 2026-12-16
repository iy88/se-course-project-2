package io.github.iy88.project2.course;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Minimal account display-name lookup owned by the consuming course slice. The adapter lives in
 * backend-app; the course module never reads account tables.
 */
public interface CourseAccountNames {
    Map<UUID, String> displayNames(Collection<UUID> accountIds);

    // True only for an approved teacher or an enabled administrator.
    boolean eligibleMaintainer(UUID accountId);

    boolean administrator(UUID accountId);
}
