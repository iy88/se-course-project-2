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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;

class AccountAvatarMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");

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
        try (var messaging = messaging(tasks, cleanup, Clock.fixed(NOW, ZoneOffset.UTC),
                AccountAvatarMessaging.Limits.defaults())) {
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
    void publishesOwnedRouteOnlyWhenTheRuntimeIsOpen() throws Exception {
        var runtime = mock(RuntimeStateStore.class);
        var outbox = mock(OutboxStore.class);
        var tasks = new AccountAvatarCleanupTasks(runtime, outbox);
        UUID epoch = UUID.randomUUID();
        try (var messaging = messaging(tasks, mock(AccountAvatarCleanup.class), Clock.fixed(NOW, ZoneOffset.UTC),
                new AccountAvatarMessaging.Limits(4, 1, 1, 500, 250))) {
            when(runtime.current()).thenReturn(Optional.empty());
            messaging.publishDue();
            verifyNoInteractions(outbox);

            when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.OPEN, epoch, "test")));
            when(outbox.due(epoch, AccountAvatarCleanupTasks.ROUTE, 4, NOW)).thenReturn(List.of());
            messaging.publishDue();
            verify(outbox).due(epoch, AccountAvatarCleanupTasks.ROUTE, 4, NOW);
            assertThat(messaging.publishScanIntervalMs()).isEqualTo(250);

            when(outbox.due(epoch, AccountAvatarCleanupTasks.ROUTE, 4, NOW))
                    .thenThrow(new IllegalStateException("database"));
            messaging.publishImmediately();
        }
    }

    @Test
    void rejectsInvalidMessagingLimitsAndEmptyReferences() {
        assertThatThrownBy(() -> new AccountAvatarMessaging.Limits(0, 1, 1, 100, 100))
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
                Clock.fixed(NOW, ZoneOffset.UTC), AccountAvatarMessaging.Limits.defaults())) {
            assertThat(messaging.process(new ReceivedMessage(full.messageId(), false,
                    new MessageEnvelopeCodec().encode(full)))).isEqualTo(DeliveryDisposition.STALE);
        }
    }

    @Test
    void readsAvatarMessagingLimitsFromTheEnvironment() {
        assertThat(AccountAvatarMessaging.Limits.from(limitsEnvironment("10", "1", "1", "3000", "1000")))
                .isEqualTo(AccountAvatarMessaging.Limits.defaults());
        assertThat(AccountAvatarMessaging.Limits.from(limitsEnvironment("25", "3", "5", "4500", "250")))
                .isEqualTo(new AccountAvatarMessaging.Limits(25, 3, 5, 4_500, 250));
    }

    @Test
    void rejectsMissingBlankAndInvalidAvatarMessagingLimits() {
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(
                limitsEnvironment("10", "1", "", "3000", "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(
                limitsEnvironment("10", "1", "1", "not-a-number", "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(
                limitsEnvironment("101", "1", "1", "3000", "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(
                limitsEnvironment("10", "65", "1", "3000", "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> AccountAvatarMessaging.Limits.from(
                limitsEnvironment("10", "1", "1", "3000", "3600001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS");
    }

    private static AccountAvatarMessaging messaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            Clock clock, AccountAvatarMessaging.Limits limits) {
        return new AccountAvatarMessaging(tasks, cleanup, mock(CachingConnectionFactory.class),
                mock(CachingConnectionFactory.class), clock, limits);
    }

    private static MockEnvironment limitsEnvironment(String publishBatch, String consumerConcurrency,
            String consumerPrefetch, String publishConfirmTimeoutMs, String publishScanIntervalMs) {
        return new MockEnvironment()
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH", publishBatch)
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", consumerConcurrency)
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", consumerPrefetch)
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", publishConfirmTimeoutMs)
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS", publishScanIntervalMs);
    }
}
