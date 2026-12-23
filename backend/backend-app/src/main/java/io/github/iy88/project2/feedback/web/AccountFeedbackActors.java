package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.feedback.FeedbackActors;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** Adapts the account identity contract to the feedback handler projection. */
@Component
class AccountFeedbackActors implements FeedbackActors {
    private final AccountSessionIdentity identities;

    AccountFeedbackActors(AccountSessionIdentity identities) {
        this.identities = identities;
    }

    @Override
    public Optional<Actor> find(UUID accountId) {
        return identities.findIdentity(accountId)
                .map(identity -> new Actor(identity.accountId(), identity.displayName(),
                        identity.role().name().toLowerCase(Locale.ROOT), identity.email()));
    }
}
