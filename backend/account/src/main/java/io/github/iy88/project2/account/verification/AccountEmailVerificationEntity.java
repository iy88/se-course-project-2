package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_email_verification", schema = "public")
public class AccountEmailVerificationEntity {
    @Id
    private UUID id;

    @Column(name = "email_normalized")
    private String emailNormalized;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose")
    private Purpose purpose;

    @Column(name = "operation_scope")
    private String operationScope;

    @Column(name = "invitation_id")
    private UUID invitationId;

    @Column(name = "account_id")
    private UUID accountId;

    @Column(name = "credential_version")
    private Long credentialVersion;

    @Column(name = "pair_id")
    private UUID pairId;

    @Column(name = "side")
    private String side;

    @Column(name = "entry_digest")
    private String entryDigest;

    @Column(name = "code_digest")
    private String codeDigest;

    @Column(name = "protected_code")
    private String protectedCode;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "failed_attempts")
    private int failedAttempts;

    @Column(name = "delivery_attempts")
    private int deliveryAttempts;

    @Column(name = "next_delivery_at")
    private Instant nextDeliveryAt;

    @Column(name = "delivery_attempt_id")
    private UUID deliveryAttemptId;

    @Column(name = "delivery_deadline")
    private Instant deliveryDeadline;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    protected AccountEmailVerificationEntity() {
    }

    public AccountEmailVerificationEntity(UUID id, String emailNormalized, Purpose purpose, String operationScope,
            UUID invitationId, UUID accountId, Long credentialVersion, UUID pairId, String side, String entryDigest,
            String codeDigest, String protectedCode, Instant expiresAt, Instant now) {
        this.id = id;
        this.emailNormalized = emailNormalized;
        this.purpose = purpose;
        this.operationScope = operationScope;
        this.invitationId = invitationId;
        this.accountId = accountId;
        this.credentialVersion = credentialVersion;
        this.pairId = pairId;
        this.side = side;
        this.entryDigest = entryDigest;
        this.codeDigest = codeDigest;
        this.protectedCode = protectedCode;
        this.expiresAt = expiresAt;
        this.nextDeliveryAt = now;
        this.failedAttempts = 0;
        this.deliveryAttempts = 0;
    }

    public UUID id() {
        return id;
    }

    public String emailNormalized() {
        return emailNormalized;
    }

    public Purpose purpose() {
        return purpose;
    }

    public String operationScope() {
        return operationScope;
    }

    public UUID invitationId() {
        return invitationId;
    }

    public UUID accountId() {
        return accountId;
    }

    public Long credentialVersion() {
        return credentialVersion;
    }

    public UUID pairId() {
        return pairId;
    }

    public String side() {
        return side;
    }

    public String entryDigest() {
        return entryDigest;
    }

    public String codeDigest() {
        return codeDigest;
    }

    public String protectedCode() {
        return protectedCode;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public int failedAttempts() {
        return failedAttempts;
    }

    public int deliveryAttempts() {
        return deliveryAttempts;
    }

    public Instant nextDeliveryAt() {
        return nextDeliveryAt;
    }

    public UUID deliveryAttemptId() {
        return deliveryAttemptId;
    }

    public Instant deliveryDeadline() {
        return deliveryDeadline;
    }

    public boolean active(Instant now) {
        return consumedAt == null && revokedAt == null && expiresAt.isAfter(now);
    }

    public void claimDelivery(UUID attempt, Instant deadline) {
        deliveryAttemptId = attempt;
        deliveryDeadline = expiresAt.isBefore(deadline) ? expiresAt : deadline;
        deliveryAttempts++;
    }

    public boolean deliveryInFlight(Instant now) {
        return deliveryDeadline != null && deliveryDeadline.isAfter(now) && protectedCode != null
                && active(now);
    }

    public boolean mayDeliver(UUID attempt, Instant now) {
        return deliveryAttemptId != null && deliveryAttemptId.equals(attempt) && deliveryDeadline != null
                && deliveryDeadline.isAfter(now) && protectedCode != null && active(now);
    }

    public void finishDelivery(UUID attempt, boolean sent, Instant now, Instant nextDeliveryAt) {
        if (sent) {
            deliveredAt = now;
        }
        if (sent || deliveryAttempts >= 3) {
            protectedCode = null;
        }
        deliveryAttemptId = null;
        deliveryDeadline = null;
        this.nextDeliveryAt = nextDeliveryAt;
    }
}
