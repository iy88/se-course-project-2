package io.github.iy88.project2.material.kernel;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Display names for account identifiers referenced by material views.
 *
 * <p>The account module owns those rows; the material slice only asks for a display projection. The
 * implementation lives outside this module so no private account table is read here.
 */
public interface MaterialAccounts {
    Map<UUID, String> displayNames(Collection<UUID> accountIds);

    /** True when the account may own maintained content (approved teacher or administrator). */
    boolean eligibleMaintainer(UUID accountId);

    default MaterialViews.AccountSummary summary(UUID accountId) {
        if (accountId == null) {
            return null;
        }
        String name = displayNames(java.util.List.of(accountId)).get(accountId);
        return new MaterialViews.AccountSummary(accountId, name == null ? "" : name);
    }
}
