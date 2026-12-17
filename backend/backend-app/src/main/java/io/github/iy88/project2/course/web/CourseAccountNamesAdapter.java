package io.github.iy88.project2.course.web;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.course.CourseAccountEligibility;
import io.github.iy88.project2.course.CourseFailure;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Resolves display names and eligibility from the shared account contract. */
@Component
class CourseAccountNamesAdapter implements CourseAccountNames, CourseAccountEligibility {
    private final ObjectProvider<AccountSessionIdentity> identities;

    CourseAccountNamesAdapter(ObjectProvider<AccountSessionIdentity> identities) {
        this.identities = identities;
    }

    @Override
    public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
        AccountSessionIdentity identity = identities.getIfAvailable();
        if (identity == null) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        try {
            for (UUID accountId : accountIds) {
                identity.findIdentity(accountId)
                        .ifPresent(value -> names.put(value.accountId(), value.displayName()));
            }
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
        return names;
    }

    @Override
    public boolean eligibleMaintainer(UUID accountId) {
        AccountSessionIdentity identity = identities.getIfAvailable();
        if (identity == null) {
            return false;
        }
        try {
            return identity.findIdentity(accountId)
                    .map(value -> value.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && value.accessLevel().grants(AccessLevel.TEACHER))
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            return false;
        }
    }

    @Override
    public boolean administrator(UUID accountId) {
        AccountSessionIdentity identity = identities.getIfAvailable();
        if (identity == null) {
            return false;
        }
        try {
            return identity.findIdentity(accountId)
                    .map(value -> value.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && value.accessLevel() == AccessLevel.ADMIN)
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            return false;
        }
    }

    @Override
    public boolean eligibleMaintainerOrUnavailable(UUID accountId) {
        AccountSessionIdentity identity = requireIdentity();
        try {
            return identity.findIdentity(accountId)
                    .map(value -> value.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && value.accessLevel().grants(AccessLevel.TEACHER))
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
    }

    @Override
    public boolean administratorOrUnavailable(UUID accountId) {
        AccountSessionIdentity identity = requireIdentity();
        try {
            return identity.findIdentity(accountId)
                    .map(value -> value.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && value.accessLevel() == AccessLevel.ADMIN)
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
    }

    private AccountSessionIdentity requireIdentity() {
        AccountSessionIdentity identity = identities.getIfAvailable();
        if (identity == null) {
            throw CourseFailure.unavailable();
        }
        return identity;
    }
}
