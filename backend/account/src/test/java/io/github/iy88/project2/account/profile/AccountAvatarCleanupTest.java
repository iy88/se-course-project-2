package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class AccountAvatarCleanupTest {

    private static final UUID EPOCH = UUID.randomUUID();

    private final AccountAvatarCleanupRepository rows = mock(AccountAvatarCleanupRepository.class);
    private final AccountLifecycleRepository accounts = mock(AccountLifecycleRepository.class);
    private final AccountAvatarCleanupTasks tasks = mock(AccountAvatarCleanupTasks.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<AccountAvatarStorage> storageProvider = mock(ObjectProvider.class);
    private final AccountAvatarStorage storage = mock(AccountAvatarStorage.class);
    private final AccountAvatarCleanup cleanup = new AccountAvatarCleanup(rows, accounts, tasks, runtime,
            storageProvider);

    @Test
    void fallbackDeletesDueUnreferencedObjectAndDefersFailures() {
        openGate();
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(entry));
        cleanup.cleanupOne();
        verify(storage).delete(key);
        verify(rows).remove(entry);

        var failed = new AccountAvatarCleanupEntity(AvatarObjectKeys.staging(UUID.randomUUID()),
                Instant.now().minusSeconds(60));
        doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(failed.objectKey());
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(failed));
        cleanup.cleanupOne();
        assertThat(failed.attempts()).isEqualTo(1);
        assertThat(failed.availableAt()).isAfter(Instant.now().plusSeconds(30));
        verify(rows, never()).remove(failed);
    }

    @Test
    void fallbackDoesNotDeleteCurrentAvatarOrRunWithoutStorage() {
        when(storageProvider.getIfAvailable()).thenReturn(null);
        cleanup.cleanupOne();
        verifyNoInteractions(rows);

        when(storageProvider.getIfAvailable()).thenReturn(storage);
        openGate();
        UUID avatarId = UUID.randomUUID();
        var entry = new AccountAvatarCleanupEntity(AvatarObjectKeys.processed(avatarId),
                Instant.now().minusSeconds(60));
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(entry));
        when(accounts.avatarObjectInUse(avatarId)).thenReturn(true);
        cleanup.cleanupOne();
        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
        assertThat(entry.attempts()).isEqualTo(1);
    }

    @Test
    void consumerClaimsOnlyTheMatchingDueCleanupRecord() {
        UUID cleanupId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        when(rows.lock(cleanupId)).thenReturn(Optional.empty());
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DUPLICATE);

        var entry = new AccountAvatarCleanupEntity(key, Instant.now().plusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
        assertThat(cleanup.consume(cleanupId, "account/avatar/processed/other.png", EPOCH))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.STALE);
        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
    }

    @Test
    void consumerDeletesTheCleanupRecordObjectAndIsIdempotent() {
        openGate();
        UUID cleanupId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(storage).delete(key);
        verify(rows).remove(entry);
        verifyNoInteractions(tasks);

        when(rows.lock(cleanupId)).thenReturn(Optional.empty());
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DUPLICATE);
    }

    @Test
    void consumerDefersMissingStorageAndLeavesCurrentAvatarInPlace() {
        openGate();
        UUID cleanupId = UUID.randomUUID();
        UUID avatarId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(avatarId);
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
        when(storageProvider.getIfAvailable()).thenReturn(null);
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DEFERRED);

        when(storageProvider.getIfAvailable()).thenReturn(storage);
        when(accounts.avatarObjectInUse(avatarId)).thenReturn(true);
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
        verifyNoInteractions(tasks);
        assertThat(entry.attempts()).isEqualTo(1);
    }

    @Test
    void retriesKeepTheExistingBackoffAfterTheFirstFailure() {
        openGate();
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        Instant longAgo = Instant.now().minusSeconds(3_600);
        for (int failures = 1; failures <= 2; failures++) {
            UUID cleanupId = UUID.randomUUID();
            String key = AvatarObjectKeys.processed(UUID.randomUUID());
            var entry = new AccountAvatarCleanupEntity(key, longAgo);
            for (int attempt = 0; attempt < failures; attempt++) {
                entry.defer(1, longAgo);
            }
            when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
            doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(key);
            assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);
            Duration delay = Duration.between(Instant.now(), entry.availableAt());
            if (failures == 1) {
                assertThat(delay).isBetween(Duration.ofMinutes(4), Duration.ofMinutes(6));
            } else {
                assertThat(delay).isBetween(Duration.ofMinutes(14), Duration.ofMinutes(16));
            }
        }
    }

    @Test
    void consumerRetainsTheRecordAndSchedulesRetryAfterStorageFailure() {
        openGate();
        String key = AvatarObjectKeys.staging(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(entry.id())).thenReturn(Optional.of(entry));
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(key);

        assertThat(cleanup.consume(entry.id(), key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);

        verify(rows, never()).remove(entry);
        verifyNoInteractions(accounts);
        assertThat(entry.attempts()).isEqualTo(1);
        assertThat(entry.availableAt()).isAfter(Instant.now().plusSeconds(30));
        verify(tasks).schedule(eq(entry.id()), eq(key), eq(2), eq(entry.availableAt()));
    }

    @Test
    void scanSkipsDeletionWhenTheGateIsFencedOrRuntimeIsMissing() {
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(entry));
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, EPOCH, "test")));
        cleanup.cleanupOne();
        when(runtime.lockCurrent()).thenReturn(Optional.empty());
        cleanup.cleanupOne();
        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
        assertThat(entry.attempts()).isZero();
    }

    @Test
    void consumerRevalidatesGateAndEpochAfterLockingTheCleanupRow() {
        UUID cleanupId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, EPOCH, "test")));
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DEFERRED);
        var checkOrder = inOrder(rows, runtime);
        checkOrder.verify(rows).lock(cleanupId);
        checkOrder.verify(runtime).lockCurrent();

        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "test")));
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.STALE);
        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
        assertThat(entry.attempts()).isZero();

        UUID recoveredEpoch = UUID.randomUUID();
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, recoveredEpoch, "test")));
        assertThat(cleanup.consume(cleanupId, key, recoveredEpoch)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(storage).delete(key);
        verify(rows).remove(entry);
    }

    private void openGate() {
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
    }
}
