package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class AccountIdentityEvents {
    private final EntityManager entities;
    private final ApplicationEventPublisher publisher;

    public AccountIdentityEvents(EntityManager entities) {
        this(entities, null);
    }

    @Autowired
    public AccountIdentityEvents(EntityManager entities, ApplicationEventPublisher publisher) {
        this.entities = entities;
        this.publisher = publisher;
    }

    public void statusChange(AccountEntity account, AccountEntity actor, AccountStatus from, String reason, Instant now) {
        entities.persist(new AccountStatusChangeEntity(account.id(), from, account.accountStatus(), actor.id(),
                actor.role(), reason, now));
        identityChange(account, "ACCOUNT_" + account.accountStatus().name(), reason, now);
    }

    public void identityChange(AccountEntity account, String changeType, String reason, Instant now) {
        UUID changeId = UUID.randomUUID();
        entities.persist(new IdentityChangeEntity(changeId, account.id(), changeType, reason, now));
        AccountEligibilityChanged.Kind kind = AccountEligibilityChanged.kindOf(changeType);
        if (publisher != null && kind != null) {
            // Synchronous listeners join this transaction; a listener failure rolls the change back.
            publisher.publishEvent(new AccountEligibilityChanged(changeId, account.id(), kind, reason, now));
        }
    }
}
