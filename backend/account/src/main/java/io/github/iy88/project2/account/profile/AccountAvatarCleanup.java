package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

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
    private final RuntimeStateStore runtime;
    private final ObjectProvider<AccountAvatarStorage> storage;

    AccountAvatarCleanup(AccountAvatarCleanupRepository cleanupRows, AccountLifecycleRepository accounts,
            AccountAvatarCleanupTasks tasks, RuntimeStateStore runtime,
            ObjectProvider<AccountAvatarStorage> storage) {
        this.cleanupRows = cleanupRows;
        this.accounts = accounts;
        this.tasks = tasks;
        this.runtime = runtime;
        this.storage = storage;
    }

    @Transactional
    public void cleanupOne() {
        if (storage.getIfAvailable() == null) {
            return;
        }
        Instant now = Instant.now();
        cleanupRows.nextDue(now).ifPresent(entry -> deleteProtected(entry, now, null, false));
    }

    @Transactional
    public DeliveryDisposition consume(UUID cleanupId, String objectKey, UUID recoveryEpoch) {
        if (recoveryEpoch == null) {
            throw new IllegalArgumentException("Recovery epoch is required");
        }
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
        return deleteProtected(entry, now, recoveryEpoch, true);
    }

    private DeliveryDisposition deleteProtected(AccountAvatarCleanupEntity entry, Instant now, UUID expectedEpoch,
            boolean retryOnFailure) {
        // Scan and consumer lock the cleanup row first, then hold a share lock on the runtime gate
        // row through OSS deletion so gate or epoch updates cannot interleave with deletion.
        var state = runtime.lockCurrent();
        if (state.isEmpty()) {
            return DeliveryDisposition.DEFERRED;
        }
        if (expectedEpoch != null && !state.get().recoveryEpoch().equals(expectedEpoch)) {
            return DeliveryDisposition.STALE;
        }
        if (state.get().gateState() != AsyncRuntimeState.GateState.OPEN) {
            return DeliveryDisposition.DEFERRED;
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
            if (retryOnFailure) {
                tasks.schedule(entry.id(), entry.objectKey(), entry.attempts() + 1, entry.availableAt());
            }
            return DeliveryDisposition.PROCESSED;
        }
        cleanupRows.remove(entry);
        return DeliveryDisposition.PROCESSED;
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
