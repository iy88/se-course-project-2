package io.github.iy88.project2.account.verification;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_security_request", schema = "public")
public class AccountSecurityRequestEntity {
    @EmbeddedId
    private AccountSecurityRequestKey id;

    @Column(name = "input_digest")
    private String inputDigest;

    @Column(name = "first_id")
    private UUID firstId;

    @Column(name = "second_id")
    private UUID secondId;

    @Column(name = "verification_expires_at")
    private Instant verificationExpiresAt;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected AccountSecurityRequestEntity() {
    }

    public AccountSecurityRequestEntity(AccountSecurityRequestKey id, String inputDigest, UUID firstId, UUID secondId,
            Instant verificationExpiresAt, String errorCode, Instant expiresAt) {
        this.id = id;
        this.inputDigest = inputDigest;
        this.firstId = firstId;
        this.secondId = secondId;
        this.verificationExpiresAt = verificationExpiresAt;
        this.errorCode = errorCode;
        this.expiresAt = expiresAt;
    }

    public String inputDigest() {
        return inputDigest;
    }

    public UUID firstId() {
        return firstId;
    }

    public UUID secondId() {
        return secondId;
    }

    public Instant verificationExpiresAt() {
        return verificationExpiresAt;
    }

    public String errorCode() {
        return errorCode;
    }
}
