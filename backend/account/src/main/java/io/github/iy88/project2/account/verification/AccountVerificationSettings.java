package io.github.iy88.project2.account.verification;

import java.time.Duration;

public record AccountVerificationSettings(Duration invitationTtl, Duration emailVerificationTtl) {
    public AccountVerificationSettings {
        requirePositive("ACCOUNT_INVITATION_TTL", invitationTtl);
        requirePositive("ACCOUNT_EMAIL_VERIFICATION_TTL", emailVerificationTtl);
    }

    public static AccountVerificationSettings parse(String invitationTtl, String emailVerificationTtl) {
        return new AccountVerificationSettings(duration("ACCOUNT_INVITATION_TTL", invitationTtl),
                duration("ACCOUNT_EMAIL_VERIFICATION_TTL", emailVerificationTtl));
    }

    private static Duration duration(String key, String value) {
        try {
            return Duration.parse(value);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(key + " must be an ISO-8601 duration", invalid);
        }
    }

    private static void requirePositive(String key, Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(key + " must be greater than zero");
        }
    }
}
