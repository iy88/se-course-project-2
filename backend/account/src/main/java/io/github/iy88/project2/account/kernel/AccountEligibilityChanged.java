package io.github.iy88.project2.account.kernel;

import java.time.Instant;
import java.util.UUID;

/**
 * In-process eligibility fact published after the account change is persisted in the caller's
 * transaction. Consumers re-check current state through their own ports instead of reading account
 * tables.
 */
public record AccountEligibilityChanged(UUID changeId, UUID accountId, Kind kind, String reason, Instant occurredAt) {

    public enum Kind {
        ACCOUNT_DISABLED,
        ACCOUNT_ENABLED,
        QUALIFICATION_APPROVED,
        QUALIFICATION_REJECTED
    }

    public static Kind kindOf(String changeType) {
        for (Kind candidate : Kind.values()) {
            if (candidate.name().equals(changeType)) {
                return candidate;
            }
        }
        return null;
    }
}
