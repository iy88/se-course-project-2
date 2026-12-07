package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.UUID;

import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account_invitation", schema = "public")
class AccountInvitationEntity {
    @Id
    private UUID id;

    @Column(name = "email_normalized")
    private String email;

    @Enumerated(EnumType.STRING)
    private Role role;

    @Column(name = "inviter_account_id")
    private UUID inviterAccountId;

    @Column(name = "invitation_status")
    private String invitationStatus;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "initial_delivery_queued_at")
    private Instant initialDeliveryQueuedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "accepted_account_id")
    private UUID acceptedAccountId;

    protected AccountInvitationEntity() {}

    AccountInvitationEntity(String email, Role role, UUID inviterAccountId, Instant createdAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.email = email;
        this.role = role;
        this.inviterAccountId = inviterAccountId;
        this.invitationStatus = "PENDING";
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    UUID id() {
        return id;
    }

    Role role() {
        return role;
    }

    UUID inviterAccountId() {
        return inviterAccountId;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    void markInitialDeliveryQueued(Instant timestamp) {
        initialDeliveryQueuedAt = timestamp;
    }

    void expire() {
        invitationStatus = "EXPIRED";
    }

    void accept(UUID accountId, Instant timestamp) {
        invitationStatus = "ACCEPTED";
        acceptedAccountId = accountId;
        acceptedAt = timestamp;
    }

    AccountLifecycleViews.Invitation view() {
        return new AccountLifecycleViews.Invitation(id, invitationStatus, expiresAt);
    }
}
