package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.notification.ActiveAdministratorReader;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Read-only account projection for maintenance-side domain service calls. */
final class DemoAccountDirectory implements CourseAccountNames, MaterialAccounts, ActiveAdministratorReader {
    private final DemoContext context;

    DemoAccountDirectory(DemoContext context) {
        this.context = context;
    }

    @Override
    public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
        Map<UUID, String> names = new LinkedHashMap<>();
        for (UUID accountId : accountIds) {
            names.put(accountId, accountName(accountId));
        }
        return names;
    }

    @Override
    public boolean eligibleMaintainer(UUID accountId) {
        String role = role(accountId);
        return "TEACHER".equals(role) || "ADMIN".equals(role);
    }

    @Override
    public boolean administrator(UUID accountId) {
        return "ADMIN".equals(role(accountId));
    }

    @Override
    public Set<UUID> listActiveAdministratorIds() {
        return context.accounts.values().stream()
                .filter(account -> "ADMIN".equals(account.roleUpper()))
                .map(DemoContext.AccountInfo::id)
                .collect(Collectors.toUnmodifiableSet());
    }

    private String accountName(UUID accountId) {
        for (DemoContext.AccountInfo account : context.accounts.values()) {
            if (account.id().equals(accountId)) {
                return account.name();
            }
        }
        return accountId.toString();
    }

    private String role(UUID accountId) {
        for (DemoContext.AccountInfo account : context.accounts.values()) {
            if (account.id().equals(accountId)) {
                return account.roleUpper();
            }
        }
        return null;
    }
}
