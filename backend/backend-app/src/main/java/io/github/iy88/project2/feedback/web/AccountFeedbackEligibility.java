package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.account.session.AccountIdentityProvider;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.feedback.FeedbackEligibility;

import java.util.UUID;

import org.springframework.stereotype.Component;

/** Adapts the shared account identity contract to the feedback eligibility port. */
@Component
class AccountFeedbackEligibility implements FeedbackEligibility {
    private final AccountIdentityProvider identities;

    AccountFeedbackEligibility(AccountIdentityProvider identities) {
        this.identities = identities;
    }

    @Override
    public boolean eligibleHandler(UUID accountId) {
        try {
            return identities.requireAvailable().findIdentity(accountId)
                    .map(identity -> identity.accountStatus() == AccountSessionIdentity.AccountStatus.ENABLED
                            && identity.accessLevel().grants(AccessLevel.TEACHER))
                    .orElse(false);
        } catch (RuntimeException failure) {
            throw new FeedbackEligibility.Unavailable(failure);
        }
    }
}
