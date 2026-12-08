package io.github.iy88.project2.account.testsupport;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.account.kernel.AccountRecord;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;

import java.util.Optional;
import java.util.UUID;

/** Test-only session adapter over the real account repository and password hash. */
public final class LifecycleAccountIdentity implements AccountSessionIdentity {
    private final AccountLifecycleRepository accounts;

    public LifecycleAccountIdentity(AccountLifecycleRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public String normalizeEmail(String email) {
        return AccountEmail.normalize(email);
    }

    @Override
    public CredentialCheck verifyForSession(String email, String password) {
        var locked = accounts.accountByEmail(normalizeEmail(email), true)
                .map(AccountEntity::lockedAccount).orElse(null);
        if (locked == null || !locked.emailVerified()
                || password == null || !AccountPasswordHash.matches(password.toCharArray(), locked.passwordHash())) {
            return Rejected.INVALID_CREDENTIALS;
        }
        if (locked.identity().accountStatus() == AccountStatus.DISABLED) {
            return Rejected.DISABLED;
        }
        return new Verified(identity(locked.identity()));
    }

    @Override
    public Optional<AccountIdentity> findIdentity(UUID accountId) {
        return accounts.account(accountId, false).map(AccountEntity::lockedAccount)
                .map(locked -> identity(locked.identity()));
    }

    private static AccountIdentity identity(AccountRecord account) {
        return new AccountIdentity(account.accountId(), account.email(), account.displayName(), account.role(),
                account.teacherQualificationStatus(), account.accountStatus(), account.accessLevel(),
                account.revision(), account.credentialVersion());
    }
}
