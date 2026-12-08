package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;

import java.time.Instant;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAvatarCleanup {
    private final AccountAvatarCleanupRepository cleanupRows;
    private final ObjectProvider<AccountAvatarStorage> storage;

    AccountAvatarCleanup(AccountAvatarCleanupRepository cleanupRows, ObjectProvider<AccountAvatarStorage> storage) {
        this.cleanupRows = cleanupRows;
        this.storage = storage;
    }

    @Transactional
    public void cleanupOne() {
        var adapter = storage.getIfAvailable();
        if (adapter == null) {
            return;
        }
        var ready = cleanupRows.nextDue(Instant.now());
        ready.ifPresent(entry -> remove(adapter, entry));
    }

    private void remove(AccountAvatarStorage adapter, AccountAvatarCleanupEntity entry) {
        try {
            adapter.delete(entry.objectKey());
        } catch (AccountLifecycleFailure unavailable) {
            int delayMinutes = switch (entry.attempts()) {
                case 0 -> 1;
                case 1 -> 5;
                default -> 15;
            };
            entry.defer(delayMinutes, Instant.now());
            return;
        }
        cleanupRows.remove(entry);
    }
}
