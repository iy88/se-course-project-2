package io.github.iy88.project2.account.verification;

import java.time.Duration;

public record AccountVerificationSettings(Duration invitationTtl, Duration emailVerificationTtl,
        Duration expiredVerificationRetention) {
    public AccountVerificationSettings {
        requirePositive("ACCOUNT_INVITATION_TTL", invitationTtl);
        requirePositive("ACCOUNT_EMAIL_VERIFICATION_TTL", emailVerificationTtl);
        requirePositive("ACCOUNT_VERIFICATION_RETENTION", expiredVerificationRetention);
    }

    public AccountVerificationSettings(Duration invitationTtl, Duration emailVerificationTtl) {
        this(invitationTtl, emailVerificationTtl, Duration.ofDays(1));
    }

    public static AccountVerificationSettings parse(String invitationTtl, String emailVerificationTtl,
            String expiredVerificationRetention) {
        return new AccountVerificationSettings(duration("ACCOUNT_INVITATION_TTL", invitationTtl),
                duration("ACCOUNT_EMAIL_VERIFICATION_TTL", emailVerificationTtl),
                duration("ACCOUNT_VERIFICATION_RETENTION", expiredVerificationRetention));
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
