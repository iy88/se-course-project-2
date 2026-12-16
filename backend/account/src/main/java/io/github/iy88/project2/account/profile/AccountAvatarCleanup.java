package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAvatarCleanup {
    private final AccountAvatarCleanupRepository cleanupRows;
    private final AccountLifecycleRepository accounts;
    private final AccountAvatarCleanupTasks tasks;
    private final ObjectProvider<AccountAvatarStorage> storage;

    AccountAvatarCleanup(AccountAvatarCleanupRepository cleanupRows, AccountLifecycleRepository accounts,
            AccountAvatarCleanupTasks tasks, ObjectProvider<AccountAvatarStorage> storage) {
        this.cleanupRows = cleanupRows;
        this.accounts = accounts;
        this.tasks = tasks;
        this.storage = storage;
    }

    @Transactional
    public void cleanupOne() {
        var adapter = storage.getIfAvailable();
        if (adapter == null) {
            return;
        }
        Instant now = Instant.now();
        cleanupRows.nextDue(now).ifPresent(entry -> removeOrDefer(adapter, entry, now));
    }

    @Transactional
    public DeliveryDisposition consume(UUID cleanupId, String objectKey) {
        var entry = cleanupRows.lock(cleanupId).orElse(null);
        if (entry == null) {
            return DeliveryDisposition.DUPLICATE;
        }
        if (!entry.objectKey().equals(objectKey)) {
            return DeliveryDisposition.STALE;
        }
        Instant now = Instant.now();
        if (entry.availableAt().isAfter(now)) {
            return DeliveryDisposition.STALE;
        }
        var adapter = storage.getIfAvailable();
        if (adapter == null) {
            return DeliveryDisposition.DEFERRED;
        }
        if (currentlyUsed(entry)) {
            // Keep the record for a later replacement instead of deleting the active avatar.
            entry.defer(1, now);
            return DeliveryDisposition.PROCESSED;
        }
        try {
            adapter.delete(entry.objectKey());
        } catch (AccountLifecycleFailure unavailable) {
            defer(entry, now);
            tasks.schedule(entry.id(), entry.objectKey(), entry.attempts() + 1, entry.availableAt());
            return DeliveryDisposition.PROCESSED;
        }
        cleanupRows.remove(entry);
        return DeliveryDisposition.PROCESSED;
    }

    private void removeOrDefer(AccountAvatarStorage adapter, AccountAvatarCleanupEntity entry, Instant now) {
        if (currentlyUsed(entry)) {
            // Keep the record for a later replacement instead of deleting the active avatar.
            entry.defer(1, now);
            return;
        }
        try {
            adapter.delete(entry.objectKey());
        } catch (AccountLifecycleFailure unavailable) {
            defer(entry, now);
            return;
        }
        cleanupRows.remove(entry);
    }

    private boolean currentlyUsed(AccountAvatarCleanupEntity entry) {
        return AvatarObjectKeys.processedId(entry.objectKey())
                .filter(accounts::avatarObjectInUse)
                .isPresent();
    }

    private static void defer(AccountAvatarCleanupEntity entry, Instant now) {
        int delayMinutes = switch (entry.attempts()) {
            case 0 -> 1;
            case 1 -> 5;
            default -> 15;
        };
        entry.defer(delayMinutes, now);
    }
}
