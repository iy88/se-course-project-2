package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

class AccountVerificationMessagingTest {
    @Test
    void consumesOnlyCurrentVerificationReferencesMatchingTransportId() {
        var state = mock(RuntimeStateStore.class);
        var outbox = new AccountVerificationOutbox(state, mock(OutboxStore.class));
        var delivery = mock(AccountVerificationDelivery.class);
        var publisher = mock(CachingConnectionFactory.class);
        var consumer = mock(CachingConnectionFactory.class);
        var event = UUID.randomUUID();
        var id = UUID.randomUUID();
        var message = new MessageEnvelope(id, UUID.randomUUID(), MessageKind.TASK, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, event, 1, event, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, event.toString(), null, null);
        byte[] body = new MessageEnvelopeCodec().encode(message);
        try (var runtime = new AccountVerificationMessaging(outbox, mock(AccountVerificationStore.class), delivery,
                publisher, consumer, Clock.systemUTC(),
                new AccountVerificationSettings(java.time.Duration.ofDays(1), java.time.Duration.ofMinutes(10), java.time.Duration.ofDays(1)),
                AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()))) {
            assertThat(runtime.process(new ReceivedMessage(id, false, new byte[] {0})))
                    .isEqualTo(DeliveryDisposition.STALE);
            assertThat(runtime.process(new ReceivedMessage(UUID.randomUUID(), false, body)))
                    .isEqualTo(DeliveryDisposition.STALE);
            var received = new ReceivedMessage(id, false, body);
            when(state.current()).thenReturn(Optional.empty());
            assertThat(runtime.process(received)).isEqualTo(DeliveryDisposition.DEFERRED);
            when(state.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.FENCED, message.recoveryEpoch(), "1")));
            assertThat(runtime.process(received)).isEqualTo(DeliveryDisposition.DEFERRED);
            verifyNoInteractions(delivery);
            when(state.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.OPEN, message.recoveryEpoch(), "1")));
            when(delivery.deliver(event)).thenReturn(DeliveryDisposition.PROCESSED);
            assertThat(runtime.process(new ReceivedMessage(id, true, body)))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            verify(delivery).deliver(event);
        }
    }

    @Test
    void publishesOnlyWhenGateOpenAndCleansExpiredVerifications() throws Exception {
        var outbox = mock(AccountVerificationOutbox.class);
        var store = mock(AccountVerificationStore.class);
        var persisted = mock(OutboxStore.class);
        var publisher = mock(CachingConnectionFactory.class);
        var consumer = mock(CachingConnectionFactory.class);
        Instant now = Instant.parse("2026-12-07T13:00:00Z");
        UUID epoch = UUID.randomUUID();
        when(outbox.store()).thenReturn(persisted);
        when(outbox.openEpoch()).thenReturn(Optional.empty(), Optional.of(epoch));
        when(persisted.due(epoch, AccountVerificationOutbox.ROUTE, 10, now)).thenReturn(List.of());
        var verification = new AccountVerificationSettings(java.time.Duration.ofDays(1),
                java.time.Duration.ofMinutes(10), java.time.Duration.ofDays(1));
        try (var runtime = new AccountVerificationMessaging(outbox, store, mock(AccountVerificationDelivery.class),
                publisher, consumer, Clock.fixed(now, ZoneOffset.UTC), verification,
                AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()))) {
            runtime.publishDue();
            runtime.publishDue();
            runtime.cleanup();
        }
        verify(persisted).due(epoch, AccountVerificationOutbox.ROUTE, 10, now);
        verify(store).cleanExpired(now, verification.expiredVerificationRetention());
    }

    @Test
    void validatesReferenceShapeAndFencesAnOldRecoveryEpoch() {
        var state = mock(RuntimeStateStore.class);
        var outbox = new AccountVerificationOutbox(state, mock(OutboxStore.class));
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        when(state.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, epoch, "1")));
        assertThat(outbox.deliveryFence(valid(id, epoch))).contains(DeliveryDisposition.DEFERRED);
        assertThat(outbox.deliveryFence(valid(id, UUID.randomUUID()))).contains(DeliveryDisposition.STALE);
        assertThat(outbox.deliveryFence(new MessageEnvelope(id, epoch, MessageKind.EVENT, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, id, 1, id, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, id.toString(), null, null))).contains(DeliveryDisposition.STALE);
        assertThat(outbox.deliveryFence(new MessageEnvelope(id, epoch, MessageKind.TASK, "1", "account",
                AccountVerificationOutbox.EVENT_TYPE, id, 1, id, AccountVerificationOutbox.EXCHANGE,
                AccountVerificationOutbox.ROUTING_KEY, 1, UUID.randomUUID().toString(), null, null))).contains(DeliveryDisposition.STALE);
    }

    private static MessageEnvelope valid(UUID id, UUID epoch) {
        return new MessageEnvelope(id, epoch, MessageKind.TASK, "1", "account", AccountVerificationOutbox.EVENT_TYPE,
                id, 1, id, AccountVerificationOutbox.EXCHANGE, AccountVerificationOutbox.ROUTING_KEY, 1,
                id.toString(), null, null);
    }

}
