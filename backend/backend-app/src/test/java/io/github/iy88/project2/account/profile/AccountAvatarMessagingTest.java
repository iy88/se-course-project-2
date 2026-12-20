package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;

class AccountAvatarMessagingTest {

    @Test
    void consumesOnlyCurrentMatchingCleanupTasks() {
        var runtime = mock(RuntimeStateStore.class);
        var outbox = mock(OutboxStore.class);
        var cleanup = mock(AccountAvatarCleanup.class);
        var tasks = new AccountAvatarCleanupTasks(runtime, outbox);
        UUID cleanupId = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        String objectKey = "account/avatar/processed/" + UUID.randomUUID() + ".png";
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1",
                AccountAvatarCleanupTasks.PRODUCER, AccountAvatarCleanupTasks.TASK_TYPE, cleanupId, 1, cleanupId,
                AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.ROUTING_KEY, 1, objectKey, null, null);
        byte[] body = new MessageEnvelopeCodec().encode(envelope);
        try (var messaging = messaging(tasks, cleanup, AccountAvatarMessaging.Limits.defaults())) {
            assertThat(messaging.process(new ReceivedMessage(envelope.messageId(), false, new byte[] {0})))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(messaging.process(new ReceivedMessage(UUID.randomUUID(), false, body)))
                    .isEqualTo(DeliveryDisposition.STALE);
            var received = new ReceivedMessage(envelope.messageId(), false, body);
            when(runtime.current()).thenReturn(Optional.empty());
            assertThat(messaging.process(received)).isEqualTo(DeliveryDisposition.DEFERRED);
            when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.FENCED, epoch, "test")));
            assertThat(messaging.process(received)).isEqualTo(DeliveryDisposition.DEFERRED);
            verifyNoInteractions(cleanup);
            when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.OPEN, epoch, "test")));
            when(cleanup.consume(cleanupId, objectKey, epoch)).thenReturn(DeliveryDisposition.PROCESSED);
            assertThat(messaging.process(received)).isEqualTo(DeliveryDisposition.PROCESSED);
            verify(cleanup).consume(cleanupId, objectKey, epoch);
            when(cleanup.consume(cleanupId, objectKey, epoch)).thenThrow(new IllegalStateException("database"));
            assertThat(messaging.process(received)).isEqualTo(DeliveryDisposition.DEFERRED);
        }
    }

    @Test
    void rejectsInvalidMessagingLimitsAndEmptyReferences() {
        assertThatThrownBy(() -> new AccountAvatarMessaging.Limits(0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        var runtime = mock(RuntimeStateStore.class);
        var full = new MessageEnvelope(UUID.randomUUID(), UUID.randomUUID(), MessageKind.TASK, "1",
                AccountAvatarCleanupTasks.PRODUCER, AccountAvatarCleanupTasks.TASK_TYPE, UUID.randomUUID(), 1,
                UUID.randomUUID(), AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.ROUTING_KEY, 1,
                "account/avatar/processed/" + UUID.randomUUID() + ".png", null, null);
        var tasks = new AccountAvatarCleanupTasks(runtime, mock(OutboxStore.class));
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, full.recoveryEpoch(), "test")));
        try (var messaging = messaging(tasks, mock(AccountAvatarCleanup.class),
                AccountAvatarMessaging.Limits.defaults())) {
            assertThat(messaging.process(new ReceivedMessage(full.messageId(), false,
                    new MessageEnvelopeCodec().encode(full)))).isEqualTo(DeliveryDisposition.STALE);
        }
    }

    @Test
    void readsAvatarMessagingLimitsFromTheEnvironment() {
        assertThat(AccountAvatarMessaging.Limits.from(limitsEnvironment("1", "1")))
                .isEqualTo(AccountAvatarMessaging.Limits.defaults());
        assertThat(AccountAvatarMessaging.Limits.from(limitsEnvironment("3", "5")))
                .isEqualTo(new AccountAvatarMessaging.Limits(3, 5));
    }

    @Test
    void rejectsMissingBlankAndInvalidAvatarMessagingLimits() {
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(limitsEnvironment("1", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(limitsEnvironment("0", "1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(limitsEnvironment("1", "65")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
    }

    private static AccountAvatarMessaging messaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            AccountAvatarMessaging.Limits limits) {
        return new AccountAvatarMessaging(tasks, cleanup, mock(CachingConnectionFactory.class), limits);
    }

    private static MockEnvironment limitsEnvironment(String consumerConcurrency, String consumerPrefetch) {
        return new MockEnvironment()
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", consumerConcurrency)
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", consumerPrefetch);
    }
}
