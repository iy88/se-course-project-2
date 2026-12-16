package io.github.iy88.project2.account.profile;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_avatar_cleanup", schema = "public")
public class AccountAvatarCleanupEntity {
    @Id
    private UUID id;

    @Column(name = "object_key")
    private String objectKey;

    @Column(name = "available_at")
    private Instant availableAt;

    @Column(name = "attempts")
    private int attempts;

    protected AccountAvatarCleanupEntity() {
    }

    public AccountAvatarCleanupEntity(String objectKey, Instant availableAt) {
        this.id = UUID.randomUUID();
        this.objectKey = objectKey;
        this.availableAt = availableAt;
        this.attempts = 0;
    }

    public UUID id() {
        return id;
    }

    public String objectKey() {
        return objectKey;
    }

    public int attempts() {
        return attempts;
    }

    public Instant availableAt() {
        return availableAt;
    }

    void pullForward(Instant instant) {
        if (instant.isBefore(availableAt)) {
            availableAt = instant;
        }
    }

    public void defer(int delayMinutes, Instant now) {
        attempts++;
        availableAt = now.plusSeconds(delayMinutes * 60L);
    }
}
