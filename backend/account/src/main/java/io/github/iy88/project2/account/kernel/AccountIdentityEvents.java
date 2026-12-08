package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;

@Component
public class AccountIdentityEvents {
    private final EntityManager entities;

    public AccountIdentityEvents(EntityManager entities) {
        this.entities = entities;
    }

    public void statusChange(AccountEntity account, AccountEntity actor, AccountStatus from, String reason, Instant now) {
        entities.persist(new AccountStatusChangeEntity(account.id(), from, account.accountStatus(), actor.id(),
                actor.role(), reason, now));
        identityChange(account, "ACCOUNT_" + account.accountStatus().name(), reason, now);
    }

    public void identityChange(AccountEntity account, String changeType, String reason, Instant now) {
        // Identity facts are recorded for future subscribers. Delivery tracking and outbox rows
        // stay absent until the corresponding subscriber topology exists.
        UUID changeId = UUID.randomUUID();
        entities.persist(new IdentityChangeEntity(changeId, account.id(), changeType, reason, now));
    }
}
