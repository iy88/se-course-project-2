package io.github.iy88.project2.account.session;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "session_guard", schema = "public")
public class SessionGuardEntity {
    @Id
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "account_id")
    UUID accountId;
    @Column(name = "token_digest")
    String tokenDigest;
    @Column(name = "csrf_digest")
    String csrfDigest;
    @Column(name = "credential_version")
    long credentialVersion;
    @Column(name = "issued_at")
    Instant issuedAt;
    @Column(name = "absolute_expires_at")
    Instant absoluteExpiresAt;

    protected SessionGuardEntity() { }

    public SessionGuardEntity(UUID sessionId, UUID accountId, String tokenDigest, String csrfDigest,
            long credentialVersion, Instant issuedAt, Instant absoluteExpiresAt) {
        this.sessionId = sessionId;
        this.accountId = accountId;
        this.tokenDigest = tokenDigest;
        this.csrfDigest = csrfDigest;
        this.credentialVersion = credentialVersion;
        this.issuedAt = issuedAt;
        this.absoluteExpiresAt = absoluteExpiresAt;
    }
}
