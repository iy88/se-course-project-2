package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountIdentityChangeService.IdentityChangeView;
import io.github.iy88.project2.account.kernel.IdentityChangeDeliveryEntity.DeliveryExecutionContext;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

@Component
public class AccountIdentityEvents {
    private final EntityManager entities;
    private final OutboxStore outbox;
    private final RuntimeStateStore runtime;
    private final AccountIdentityChangeService handoff;

    private final SemanticEventOutbox semanticEvents;

    public AccountIdentityEvents(EntityManager entities, OutboxStore outbox, RuntimeStateStore runtime) {
        this(entities, outbox, runtime, null);
    }

    @Autowired
    public AccountIdentityEvents(EntityManager entities, OutboxStore outbox, RuntimeStateStore runtime,
            @Nullable SemanticEventOutbox semanticEvents) {
        this.entities = entities;
        this.outbox = outbox;
        this.runtime = runtime;
        this.handoff = new AccountIdentityChangeService(entities);
        this.semanticEvents = semanticEvents;
    }

    public void statusChange(AccountEntity account, AccountEntity actor, AccountStatus from, String reason, Instant now) {
        entities.persist(new AccountStatusChangeEntity(account.id(), from, account.accountStatus(), actor.id(),
                actor.role(), reason, now));
        identityChange(account, "ACCOUNT_" + account.accountStatus().name(), reason, now);
    }

    public void identityChange(AccountEntity account, String changeType, String reason, Instant now) {
        if (account == null || account.id() == null || changeType == null || !IdentityChangeContract.CHANGE_TYPES
                .contains(changeType)) {
            throw new IllegalArgumentException("Identity change is invalid");
        }
        String normalizedReason = reason == null ? "" : reason.strip();
        if (normalizedReason.isBlank()) {
            throw new IllegalArgumentException("Identity change reason is required");
        }
        Instant occurredAt = now == null ? Instant.now() : now.truncatedTo(ChronoUnit.MICROS);
        UUID changeId = UUID.randomUUID();
        entities.persist(new IdentityChangeEntity(changeId, account.id(), changeType, normalizedReason, occurredAt));
        for (IdentityChangeContract.Consumer consumer : IdentityChangeContract.CONSUMERS) {
            entities.persist(new IdentityChangeDeliveryEntity(changeId, consumer.code()));
        }
        recordOutbox(changeId, account, changeType, normalizedReason, occurredAt);
        if (semanticEvents != null && (changeType.startsWith("ACCOUNT_") || changeType.startsWith("QUALIFICATION_"))) {
            semanticEvents.accountInvalidated(account.id(), changeId.toString(), occurredAt);
        }
    }

    private void recordOutbox(UUID changeId, AccountEntity account, String changeType, String reason,
            Instant occurredAt) {
        UUID epoch = runtime.current()
                .filter(current -> current.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(AccountLifecycleFailure::unavailable);
        String payloadRef = IdentityChangeContract.payloadRef(changeId);
        for (IdentityChangeContract.Consumer consumer : IdentityChangeContract.CONSUMERS) {
            var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT,
                    IdentityChangeContract.SCHEMA_VERSION, IdentityChangeContract.PRODUCER,
                    IdentityChangeContract.SOURCE_TYPE, account.id(), account.revision(), changeId,
                    consumer.destination(), consumer.routingKey(), IdentityChangeContract.INITIAL_DISPATCH,
                    payloadRef, null, null);
            String digest = IdentityChangeContract.dedupeDigest(changeId, account.id(), changeType, reason,
                    occurredAt, consumer);
            outbox.persist(new MessageIntent(envelope, digest, occurredAt));
        }
    }

    public IdentityChangeView readIdentityChange(UUID changeId, String consumer) {
        return handoff.readIdentityChange(changeId, consumer);
    }

    public boolean completeIdentityChange(UUID changeId, String consumer, DeliveryExecutionContext context,
            Instant now) {
        return handoff.completeIdentityChange(changeId, consumer, context, now);
    }
}
