package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AccountAvatarCleanupTasksTest {

    @Test
    void schedulesStableCleanupTaskOnTheOpenEpoch() {
        var runtime = mock(RuntimeStateStore.class);
        var store = mock(OutboxStore.class);
        UUID epoch = UUID.randomUUID();
        UUID cleanupId = UUID.randomUUID();
        String objectKey = AvatarObjectKeys.processed(UUID.randomUUID());
        Instant availableAt = Instant.parse("2026-12-16T08:00:00Z");
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, epoch, "test")));
        var tasks = new AccountAvatarCleanupTasks(runtime, store);

        tasks.schedule(cleanupId, objectKey, 2, availableAt);

        var intent = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store).persist(intent.capture());
        var envelope = intent.getValue().envelope();
        assertThat(envelope.recoveryEpoch()).isEqualTo(epoch);
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.producer()).isEqualTo(AccountAvatarCleanupTasks.PRODUCER);
        assertThat(envelope.sourceType()).isEqualTo(AccountAvatarCleanupTasks.TASK_TYPE);
        assertThat(envelope.sourceId()).isEqualTo(cleanupId);
        assertThat(envelope.eventOrTaskId()).isEqualTo(cleanupId);
        assertThat(envelope.destination()).isEqualTo(AccountAvatarCleanupTasks.EXCHANGE);
        assertThat(envelope.routingKey()).isEqualTo(AccountAvatarCleanupTasks.ROUTING_KEY);
        assertThat(envelope.dispatchNo()).isEqualTo(2);
        assertThat(envelope.payloadRef()).isEqualTo(objectKey);
        assertThat(intent.getValue().availableAt()).isEqualTo(availableAt);
        assertThat(intent.getValue().dedupeDigest()).hasSize(64);
    }

    @Test
    void requiresAnOpenRuntimeAndKnownObjectKey() {
        var runtime = mock(RuntimeStateStore.class);
        var store = mock(OutboxStore.class);
        var tasks = new AccountAvatarCleanupTasks(runtime, store);
        UUID cleanupId = UUID.randomUUID();
        Instant now = Instant.now();

        when(runtime.current()).thenReturn(Optional.empty());
        assertThat(tasks.openEpoch()).isEmpty();
        UUID epoch = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, epoch, "test")));
        assertThat(tasks.openEpoch()).isEmpty();
        assertThatThrownBy(() -> tasks.schedule(cleanupId, AvatarObjectKeys.processed(cleanupId), 1, now))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
        assertThatThrownBy(() -> tasks.schedule(cleanupId, "other/object", 1, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tasks.schedule(cleanupId, AvatarObjectKeys.processed(cleanupId), 0, now))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesTaskShapeAndFencesRuntimeState() {
        var runtime = mock(RuntimeStateStore.class);
        var tasks = new AccountAvatarCleanupTasks(runtime, mock(OutboxStore.class));
        UUID cleanupId = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        String objectKey = AvatarObjectKeys.processed(cleanupId);
        MessageEnvelope valid = envelope(cleanupId, epoch, objectKey);
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, epoch, "test")));
        assertThat(tasks.deliveryFence(valid)).isEmpty();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, epoch, "test")));
        assertThat(tasks.deliveryFence(valid)).contains(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.empty());
        assertThat(tasks.deliveryFence(valid)).contains(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "test")));
        assertThat(tasks.deliveryFence(valid)).contains(DeliveryDisposition.STALE);
        assertThat(tasks.deliveryFence(envelope(cleanupId, epoch, "other/object")))
                .contains(DeliveryDisposition.STALE);
        assertThat(tasks.deliveryFence(new MessageEnvelope(valid.messageId(), epoch, MessageKind.EVENT, "1",
                AccountAvatarCleanupTasks.PRODUCER, AccountAvatarCleanupTasks.TASK_TYPE, cleanupId, 1, cleanupId,
                AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.ROUTING_KEY, 1, objectKey,
                null, null))).contains(DeliveryDisposition.STALE);
    }

    @Test
    void recognizesAvatarObjectKeys() {
        UUID id = UUID.randomUUID();
        assertThat(AvatarObjectKeys.valid(AvatarObjectKeys.staging(id))).isTrue();
        assertThat(AvatarObjectKeys.valid(AvatarObjectKeys.processed(id))).isTrue();
        assertThat(AvatarObjectKeys.processedId(AvatarObjectKeys.processed(id))).contains(id);
        assertThat(AvatarObjectKeys.processedId(AvatarObjectKeys.staging(id))).isEmpty();
        assertThat(AvatarObjectKeys.processedId("account/avatar/processed/not-a-uuid.png")).isEmpty();
        assertThat(AvatarObjectKeys.valid("account/avatar/other/" + id)).isFalse();
        assertThat(AvatarObjectKeys.valid(null)).isFalse();
        Instant now = Instant.parse("2026-12-16T08:00:00Z");
        var cleanup = new AccountAvatarCleanupEntity(AvatarObjectKeys.processed(id), now.plusSeconds(60));
        cleanup.pullForward(now);
        assertThat(cleanup.availableAt()).isEqualTo(now);
        cleanup.pullForward(now.plusSeconds(30));
        assertThat(cleanup.availableAt()).isEqualTo(now);
    }

    private static MessageEnvelope envelope(UUID cleanupId, UUID epoch, String objectKey) {
        return new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1",
                AccountAvatarCleanupTasks.PRODUCER, AccountAvatarCleanupTasks.TASK_TYPE, cleanupId, 1, cleanupId,
                AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.ROUTING_KEY, 1, objectKey,
                null, null);
    }
}
