package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountRecord;
import io.github.iy88.project2.account.kernel.LockedAccount;

import java.util.Optional;
import java.util.UUID;

final class JpaAccountRepository implements AccountRepository {

    private final JpaAccountQueries queries;

    JpaAccountRepository(JpaAccountQueries queries) {
        this.queries = queries;
    }

    @Override
    public Optional<LockedAccount> lockByEmail(String normalizedEmail) {
        return queries.lockByEmail(normalizedEmail).map(AccountEntity::lockedAccount);
    }

    @Override
    public Optional<AccountRecord> findById(UUID accountId) {
        return queries.findIdentityById(accountId);
    }
}
