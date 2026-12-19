package io.github.iy88.project2.account.kernel;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "identity_change", schema = "public")
public class IdentityChangeEntity {
    @Id
    @Column(name = "change_id")
    private UUID changeId;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "change_type")
    private String changeType;

    @Column(name = "reason")
    private String reason;

    @Column(name = "occurred_at")
    private Instant occurredAt;

    protected IdentityChangeEntity() {
    }

    public IdentityChangeEntity(UUID changeId, UUID accountId, String changeType, String reason, Instant occurredAt) {
        this.changeId = changeId;
        this.accountId = accountId;
        this.changeType = changeType;
        this.reason = reason;
        this.occurredAt = occurredAt;
    }

    public UUID changeId() {
        return changeId;
    }

    public UUID accountId() {
        return accountId;
    }

    public String changeType() {
        return changeType;
    }

    public String reason() {
        return reason;
    }

    public Instant occurredAt() {
        return occurredAt;
    }
}
