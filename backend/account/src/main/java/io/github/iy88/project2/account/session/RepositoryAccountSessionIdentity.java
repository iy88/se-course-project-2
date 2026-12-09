package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.account.kernel.AccountRecord;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DataAccessException;

final class RepositoryAccountSessionIdentity implements AccountSessionIdentity {

    // Unknown emails still pay one password-hash verification so the response does not expose
    // whether an account exists through a timing difference.
    private static final String DUMMY_HASH =
            AccountPasswordHash.encode("project2-login-dummy-password".toCharArray());

    private final AccountRepository accounts;

    RepositoryAccountSessionIdentity(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public String normalizeEmail(String email) {
        return AccountEmail.normalize(email);
    }

    @Override
    public CredentialCheck verifyForSession(String email, String password) {
        try {
            var locked = accounts.lockByEmail(AccountEmail.normalize(email));
            if (locked.isEmpty()) {
                matches(password, DUMMY_HASH);
                return Rejected.INVALID_CREDENTIALS;
            }
            var account = locked.get();
            if (!matches(password, account.passwordHash()) || !account.emailVerified()) {
                return Rejected.INVALID_CREDENTIALS;
            }
            if (account.identity().accountStatus() == AccountStatus.DISABLED) {
                return Rejected.DISABLED;
            }
            return new Verified(identity(account.identity()));
        } catch (DataAccessException unavailable) {
            throw new Unavailable(unavailable);
        }
    }

    @Override
    public Optional<AccountIdentity> findIdentity(UUID accountId) {
        try {
            return accounts.findById(accountId).map(RepositoryAccountSessionIdentity::identity);
        } catch (DataAccessException unavailable) {
            throw new Unavailable(unavailable);
        }
    }

    private static AccountIdentity identity(AccountRecord account) {
        return new AccountIdentity(account.accountId(), account.email(), account.displayName(), account.role(),
                account.teacherQualificationStatus(), account.accountStatus(), account.accessLevel(),
                account.revision(), account.credentialVersion());
    }

    private static boolean matches(String password, String storedHash) {
        if (password == null) {
            return false;
        }
        char[] characters = password.toCharArray();
        try {
            return AccountPasswordHash.matches(characters, storedHash);
        } finally {
            Arrays.fill(characters, '\0');
        }
    }
}
