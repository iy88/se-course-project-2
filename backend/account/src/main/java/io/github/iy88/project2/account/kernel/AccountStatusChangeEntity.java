package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_status_change", schema = "public")
public class AccountStatusChangeEntity {
    @Id
    private UUID id;

    @Column(name = "account_id")
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_account_status")
    private AccountStatus fromAccountStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_account_status")
    private AccountStatus toAccountStatus;

    @Column(name = "actor_id")
    private UUID actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role")
    private Role actorRole;

    @Column(name = "reason")
    private String reason;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    protected AccountStatusChangeEntity() {
    }

    public AccountStatusChangeEntity(UUID accountId, AccountStatus fromAccountStatus, AccountStatus toAccountStatus,
            UUID actorId, Role actorRole, String reason, Instant occurredAt) {
        this.id = UUID.randomUUID();
        this.accountId = accountId;
        this.fromAccountStatus = fromAccountStatus;
        this.toAccountStatus = toAccountStatus;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.reason = reason;
        this.occurredAt = occurredAt;
    }
}
