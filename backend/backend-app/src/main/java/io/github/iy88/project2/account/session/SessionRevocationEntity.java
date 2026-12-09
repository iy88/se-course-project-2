package io.github.iy88.project2.account.session;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "session_revocation", schema = "public")
class SessionRevocationEntity {
    @Id
    @Column(name = "session_id")
    UUID sessionId;
    @Column(name = "revoked_at")
    Instant revokedAt;

    protected SessionRevocationEntity() { }

    SessionRevocationEntity(UUID sessionId, Instant revokedAt) {
        this.sessionId = sessionId;
        this.revokedAt = revokedAt;
    }
}
