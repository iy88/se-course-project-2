package io.github.iy88.project2.course;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Account lookup owned by the consuming course slice. The adapter lives in
 * backend-app; the course module never reads account tables.
 */
public interface CourseAccountNames {
    Map<UUID, String> displayNames(Collection<UUID> accountIds);

    // Only for authorized course editors and the admin course list.
    default Map<UUID, CourseViews.MaintainerContact> maintainerContacts(Collection<UUID> accountIds) {
        Map<UUID, CourseViews.MaintainerContact> contacts = new java.util.HashMap<>();
        displayNames(accountIds).forEach((id, name) ->
                contacts.put(id, new CourseViews.MaintainerContact(id, name, null)));
        return contacts;
    }

    // Offline directories without a contact projection do not expose transfer candidates.
    default List<CourseViews.MaintenanceCandidate> transferCandidates(Collection<UUID> accountIds) {
        return List.of();
    }

    // True only for an approved teacher or an enabled administrator.
    boolean eligibleMaintainer(UUID accountId);

    boolean administrator(UUID accountId);
}
