package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.notification.ActiveAdministratorReader;

import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** Account-side adapter for the public notification recipient snapshot port. */
@Component
public class AccountActiveAdministratorReader implements ActiveAdministratorReader {
    private final AccountLifecycleRepository accounts;

    public AccountActiveAdministratorReader(AccountLifecycleRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public Set<UUID> listActiveAdministratorIds() {
        try {
            return accounts.activeAdministratorIds();
        } catch (RuntimeException failure) {
            throw new Unavailable(failure);
        }
    }
}
