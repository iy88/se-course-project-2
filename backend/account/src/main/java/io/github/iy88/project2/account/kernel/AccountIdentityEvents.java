package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class AccountIdentityEvents {
    private final EntityManager entities;
    private final RuntimeStateStore runtime;
    private final ObjectProvider<AccountIdentityOutbox> outboxes;

    public AccountIdentityEvents(EntityManager entities, RuntimeStateStore runtime,
            ObjectProvider<AccountIdentityOutbox> outboxes) {
        this.entities = entities;
        this.runtime = runtime;
        this.outboxes = outboxes;
    }

    public void statusChange(AccountEntity account, AccountEntity actor, AccountStatus from, String reason, Instant now) {
        entities.persist(new AccountStatusChangeEntity(account.id(), from, account.accountStatus(), actor.id(),
                actor.role(), reason, now));
        identityChange(account, "ACCOUNT_" + account.accountStatus().name(), reason, now);
    }

    public void identityChange(AccountEntity account, String changeType, String reason, Instant now) {
        AccountIdentityOutbox outbox = outboxes.getIfAvailable();
        if (outbox == null) {
            throw AccountLifecycleFailure.unavailable();
        }
        UUID epoch = runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(AccountLifecycleFailure::unavailable);
        UUID changeId = UUID.randomUUID();
        entities.persist(new IdentityChangeEntity(changeId, account.id(), changeType, reason, now));
        for (String consumer : List.of("COURSE", "FEEDBACK")) {
            entities.persist(new IdentityChangeDeliveryEntity(changeId, consumer));
            String destination = consumer.toLowerCase(java.util.Locale.ROOT);
            var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "account",
                    "account", account.id(), account.revision(), changeId, "identity.changed." + destination,
                    "identity.changed." + destination + ".0", 1, changeId.toString(), null, null);
            outbox.enqueue(new MessageIntent(envelope, changeId + ":" + consumer, now));
        }
    }
}
