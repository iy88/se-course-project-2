package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class AccountVerificationOutbox {
    static final String EXCHANGE = "project2.task";
    static final String ROUTING_KEY = "account.email-verification";
    static final String QUEUE = "project2.task.account.email-verification";
    static final String EVENT_TYPE = "account_email_verification";
    static final OutboxRoute ROUTE = new OutboxRoute(EXCHANGE, ROUTING_KEY);
    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    public AccountVerificationOutbox(RuntimeStateStore runtime, OutboxStore store) {
        this.runtime = runtime;
        this.store = store;
    }

    public Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    public OutboxStore store() {
        return store;
    }

    public void record(UUID verificationId, int dispatchNo, Instant when) {
        UUID epoch = openEpoch().orElseThrow(AccountSecurityFailures::unavailable);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", "account", EVENT_TYPE,
                verificationId, 1, verificationId, EXCHANGE, ROUTING_KEY, dispatchNo, verificationId.toString(),
                null, null);
        store.persist(new MessageIntent(envelope,
                EntryTokenCodec.digest(verificationId + ":" + dispatchNo), when));
    }

    Optional<DeliveryDisposition> deliveryFence(MessageEnvelope envelope) {
        if (!isVerificationTask(envelope)) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        var state = runtime.current();
        if (state.isEmpty()) {
            return Optional.of(DeliveryDisposition.DEFERRED);
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        return state.get().gateState() == AsyncRuntimeState.GateState.OPEN
                ? Optional.empty() : Optional.of(DeliveryDisposition.DEFERRED);
    }

    private static boolean isVerificationTask(MessageEnvelope envelope) {
        return envelope.kind() == MessageKind.TASK && "1".equals(envelope.schemaVersion())
                && "account".equals(envelope.producer()) && EVENT_TYPE.equals(envelope.sourceType())
                && EXCHANGE.equals(envelope.destination()) && ROUTING_KEY.equals(envelope.routingKey())
                && envelope.eventOrTaskId().equals(envelope.sourceId())
                && envelope.eventOrTaskId().toString().equals(envelope.payloadRef());
    }
}
