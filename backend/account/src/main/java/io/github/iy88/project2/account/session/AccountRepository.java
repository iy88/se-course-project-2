package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountRecord;
import io.github.iy88.project2.account.kernel.LockedAccount;

import java.util.Optional;
import java.util.UUID;

interface AccountRepository {
    // The caller owns the transaction; the row lock must survive until that transaction commits.
    Optional<LockedAccount> lockByEmail(String normalizedEmail);

    Optional<AccountRecord> findById(UUID accountId);
}
