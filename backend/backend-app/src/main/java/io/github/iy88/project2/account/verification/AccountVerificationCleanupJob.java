package io.github.iy88.project2.account.verification;

import java.time.Clock;
import org.springframework.scheduling.annotation.Scheduled;

/** Scheduled expired-verification cleanup; database-only work for the scheduler role. */
final class AccountVerificationCleanupJob {
    private final AccountVerificationStore store;
    private final AccountVerificationSettings verificationSettings;
    private final Clock clock;

    AccountVerificationCleanupJob(AccountVerificationStore store, AccountVerificationSettings verificationSettings,
            Clock clock) {
        this.store = store;
        this.verificationSettings = verificationSettings;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS}")
    void cleanup() {
        store.cleanExpired(clock.instant(), verificationSettings.expiredVerificationRetention());
    }
}
