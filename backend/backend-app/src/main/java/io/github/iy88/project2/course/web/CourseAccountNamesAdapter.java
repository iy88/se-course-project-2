package io.github.iy88.project2.course.web;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.CourseAccountEligibility;
import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CourseViews;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Resolves display names and eligibility from the shared account contract. */
@Component
class CourseAccountNamesAdapter implements CourseAccountNames, CourseAccountEligibility {
    private final AccountSessionIdentity identities;

    CourseAccountNamesAdapter(AccountSessionIdentity identities) {
        this.identities = Objects.requireNonNull(identities, "identities");
    }

    @Override
    public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
        Map<UUID, String> names = new HashMap<>();
        try {
            for (UUID accountId : accountIds) {
                identities.findIdentity(accountId)
                        .ifPresent(value -> names.put(value.accountId(), value.displayName()));
            }
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
        return names;
    }

    @Override
    public Map<UUID, CourseViews.MaintainerContact> maintainerContacts(Collection<UUID> accountIds) {
        Map<UUID, CourseViews.MaintainerContact> contacts = new HashMap<>();
        try {
            for (UUID id : accountIds) {
                identities.findIdentity(id).ifPresent(account -> contacts.put(id,
                        new CourseViews.MaintainerContact(id, account.displayName(), account.email())));
            }
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
        return contacts;
    }

    private static boolean eligible(AccountSessionIdentity.AccountIdentity account) {
        return account.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                && account.accessLevel().grants(AccessLevel.TEACHER);
    }

    @Override
    public List<CourseViews.MaintenanceCandidate> transferCandidates(Collection<UUID> accountIds) {
        try {
            return accountIds.stream()
                    .map(identities::findIdentity)
                    .flatMap(Optional::stream)
                    .filter(CourseAccountNamesAdapter::eligible)
                    .map(account -> new CourseViews.MaintenanceCandidate(
                            account.accountId(), account.displayName(), account.email()))
                    .sorted(Comparator.comparing(CourseViews.MaintenanceCandidate::email))
                    .toList();
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
    }

    @Override
    public boolean eligibleMaintainer(UUID accountId) {
        try {
            return identities.findIdentity(accountId)
                    .map(CourseAccountNamesAdapter::eligible)
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
    }

    @Override
    public boolean administrator(UUID accountId) {
        try {
            return identities.findIdentity(accountId)
                    .map(value -> value.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && value.accessLevel() == AccessLevel.ADMIN)
                    .orElse(false);
        } catch (AccountSessionIdentity.Unavailable failure) {
            throw CourseFailure.unavailable();
        }
    }

    @Override
    public boolean eligibleMaintainerOrUnavailable(UUID accountId) {
        return eligibleMaintainer(accountId);
    }

    @Override
    public boolean administratorOrUnavailable(UUID accountId) {
        return administrator(accountId);
    }
}
