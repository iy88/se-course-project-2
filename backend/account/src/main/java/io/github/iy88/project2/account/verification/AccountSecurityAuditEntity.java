package io.github.iy88.project2.account.verification;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_security_audit", schema = "public")
public class AccountSecurityAuditEntity {
    @Id
    private UUID id;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "security_operation")
    private String securityOperation;

    @Column(name = "created_at")
    private Instant createdAt;

    protected AccountSecurityAuditEntity() {
    }

    public AccountSecurityAuditEntity(UUID accountId, String securityOperation, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.accountId = accountId;
        this.securityOperation = securityOperation;
        this.createdAt = createdAt;
    }
}
