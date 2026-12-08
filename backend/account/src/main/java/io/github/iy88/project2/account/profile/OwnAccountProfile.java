package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Profile;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OwnAccountProfile {
    private final AccountLifecycleRepository accounts;

    OwnAccountProfile(AccountLifecycleRepository accounts) {
        this.accounts = accounts;
    }

    @Transactional(readOnly = true)
    public Profile get(UUID accountId) {
        AccountEntity account = accounts.requireAccount(accountId, false);
        AccountLifecycleRules.requireEnabled(account);
        return account.profile();
    }

    @Transactional
    public Profile update(UUID accountId, String name, Long revision) {
        String displayName = AccountLifecycleRules.name(name);
        AccountEntity account = lockCurrent(accountId, revision);
        account.changeName(displayName, Instant.now());
        return account.profile();
    }

    AccountEntity lockCurrent(UUID accountId, Long revision) {
        AccountEntity account = accounts.requireAccount(accountId, true);
        AccountLifecycleRules.requireEnabled(account);
        AccountLifecycleRules.requireRevision(revision, account.revision(), Map.of("revision", account.revision()));
        return account;
    }
}
