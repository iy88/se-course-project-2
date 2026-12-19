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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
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

class AccountAvatarCleanupTest {

    private static final UUID EPOCH = UUID.randomUUID();

    private final AccountAvatarCleanupRepository rows = mock(AccountAvatarCleanupRepository.class);
    private final AccountLifecycleRepository accounts = mock(AccountLifecycleRepository.class);
    private final AccountAvatarCleanupTasks tasks = mock(AccountAvatarCleanupTasks.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final AccountAvatarStorage storage = mock(AccountAvatarStorage.class);
    private final AccountAvatarCleanup cleanup = new AccountAvatarCleanup(rows, accounts, tasks, runtime, storage);

    @Test
    void scanDeletesDueObjectsAndDefersFailuresAndFencedRuns() {
        openGate();
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(entry));
        cleanup.cleanupOne();
        verify(storage).delete(key);
        verify(rows).remove(entry);

        UUID currentAvatar = UUID.randomUUID();
        var current = new AccountAvatarCleanupEntity(AvatarObjectKeys.processed(currentAvatar),
                Instant.now().minusSeconds(60));
        when(accounts.avatarObjectInUse(currentAvatar)).thenReturn(true);
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(current));
        cleanup.cleanupOne();
        verify(storage, never()).delete(current.objectKey());
        verify(rows, never()).remove(current);
        assertThat(current.attempts()).isEqualTo(1);

        var failed = new AccountAvatarCleanupEntity(AvatarObjectKeys.staging(UUID.randomUUID()),
                Instant.now().minusSeconds(60));
        doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(failed.objectKey());
        when(rows.nextDue(any(Instant.class))).thenReturn(Optional.of(failed));
        cleanup.cleanupOne();
        assertThat(failed.attempts()).isEqualTo(1);
        assertThat(failed.availableAt()).isAfter(Instant.now().plusSeconds(30));
        verify(rows, never()).remove(failed);

        when(runtime.lockCurrent()).thenReturn(Optional.empty());
        cleanup.cleanupOne();
        verify(storage, times(1)).delete(key);
        verify(storage, times(1)).delete(failed.objectKey());
        assertThat(failed.attempts()).isEqualTo(1);
    }

    @Test
    void consumerClaimsOnlyTheMatchingDueRecordAndRevalidatesGateAndEpoch() {
        UUID cleanupId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(UUID.randomUUID());
        when(rows.lock(cleanupId)).thenReturn(Optional.empty());
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DUPLICATE);

        var notDue = new AccountAvatarCleanupEntity(key, Instant.now().plusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(notDue));
        assertThat(cleanup.consume(cleanupId, "account/avatar/processed/other.png", EPOCH))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.STALE);

        var due = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(due));
        clearInvocations(rows, runtime);
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, EPOCH, "test")));
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.DEFERRED);
        var order = inOrder(rows, runtime);
        order.verify(rows).lock(cleanupId);
        order.verify(runtime).lockCurrent();

        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "test")));
        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.STALE);
        verify(storage, never()).delete(anyString());

        UUID recoveredEpoch = UUID.randomUUID();
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, recoveredEpoch, "test")));
        assertThat(cleanup.consume(cleanupId, key, recoveredEpoch)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(storage).delete(key);
        verify(rows).remove(due);
        verifyNoInteractions(tasks);
    }

    @Test
    void consumerSchedulesBoundedRetryAfterStorageFailure() {
        openGate();
        String key = AvatarObjectKeys.staging(UUID.randomUUID());
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(entry.id())).thenReturn(Optional.of(entry));
        doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(key);

        assertThat(cleanup.consume(entry.id(), key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);

        verify(rows, never()).remove(entry);
        verifyNoInteractions(accounts);
        assertThat(entry.attempts()).isEqualTo(1);
        assertThat(entry.availableAt()).isAfter(Instant.now().plusSeconds(30));
        verify(tasks).schedule(eq(entry.id()), eq(key), eq(2), eq(entry.availableAt()));

        var repeated = new AccountAvatarCleanupEntity(AvatarObjectKeys.processed(UUID.randomUUID()),
                Instant.now().minusSeconds(60));
        repeated.defer(1, Instant.now().minusSeconds(600));
        repeated.defer(1, Instant.now().minusSeconds(600));
        when(rows.lock(repeated.id())).thenReturn(Optional.of(repeated));
        doThrow(AccountLifecycleFailure.unavailable()).when(storage).delete(repeated.objectKey());
        Instant before = Instant.now();
        assertThat(cleanup.consume(repeated.id(), repeated.objectKey(), EPOCH))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        Duration delay = Duration.between(before, repeated.availableAt());
        assertThat(delay).isBetween(Duration.ofMinutes(14), Duration.ofMinutes(16));
    }

    @Test
    void consumerLeavesCurrentAvatarInPlace() {
        openGate();
        UUID cleanupId = UUID.randomUUID();
        UUID avatarId = UUID.randomUUID();
        String key = AvatarObjectKeys.processed(avatarId);
        var entry = new AccountAvatarCleanupEntity(key, Instant.now().minusSeconds(60));
        when(rows.lock(cleanupId)).thenReturn(Optional.of(entry));
        when(accounts.avatarObjectInUse(avatarId)).thenReturn(true);

        assertThat(cleanup.consume(cleanupId, key, EPOCH)).isEqualTo(DeliveryDisposition.PROCESSED);

        verify(storage, never()).delete(anyString());
        verify(rows, never()).remove(entry);
        verifyNoInteractions(tasks);
        assertThat(entry.attempts()).isEqualTo(1);
    }

    private void openGate() {
        when(runtime.lockCurrent()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
    }
}
