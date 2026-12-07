package io.github.iy88.project2.http;

import io.github.iy88.project2.core.async.AsyncRuntimeState;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageIntent;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxStore;
import io.github.iy88.project2.core.async.RuntimeStateStore;
import io.github.iy88.project2.postgresql.JdbcOutboxStore;
import io.github.iy88.project2.postgresql.JdbcRuntimeStateStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class AccountVerificationOutbox {
    static final String EXCHANGE = "project2.task";
    static final String ROUTING_KEY = "account.email-verification";
    static final String QUEUE = "project2.task.account.email-verification";
    static final String EVENT_TYPE = "account_email_verification";
    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    AccountVerificationOutbox(JdbcTemplate jdbc) {
        runtime = new JdbcRuntimeStateStore(jdbc);
        store = new JdbcOutboxStore(jdbc);
    }

    Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    OutboxStore store() {
        return store;
    }

    void record(UUID verificationId, int dispatchNo, Instant when) {
        UUID epoch = openEpoch().orElseThrow(AccountSecurityFailures::unavailable);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", "account", EVENT_TYPE,
                verificationId, 1, verificationId, EXCHANGE, ROUTING_KEY, dispatchNo, verificationId.toString(),
                null, null);
        store.persist(new MessageIntent(envelope,
                EntryTokenCodec.digest(verificationId + ":" + dispatchNo), when));
    }

    boolean isCurrent(MessageEnvelope envelope) {
        return envelope.kind() == MessageKind.TASK && "1".equals(envelope.schemaVersion())
                && "account".equals(envelope.producer()) && EVENT_TYPE.equals(envelope.sourceType())
                && EXCHANGE.equals(envelope.destination()) && ROUTING_KEY.equals(envelope.routingKey())
                && envelope.eventOrTaskId().equals(envelope.sourceId())
                && envelope.eventOrTaskId().toString().equals(envelope.payloadRef())
                && openEpoch().filter(envelope.recoveryEpoch()::equals).isPresent();
    }
}
