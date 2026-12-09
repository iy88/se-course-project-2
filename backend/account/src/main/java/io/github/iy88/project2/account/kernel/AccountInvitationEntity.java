package io.github.iy88.project2.account.kernel;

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
@Table(name = "account_invitation", schema = "public")
public class AccountInvitationEntity {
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

    public AccountInvitationEntity(String email, Role role, UUID inviterAccountId, Instant createdAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.email = email;
        this.role = role;
        this.inviterAccountId = inviterAccountId;
        this.invitationStatus = "PENDING";
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public UUID id() {
        return id;
    }

    public String email() {
        return email;
    }

    public Role role() {
        return role;
    }

    public UUID inviterAccountId() {
        return inviterAccountId;
    }

    public String invitationStatus() {
        return invitationStatus;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public Instant acceptedAt() {
        return acceptedAt;
    }

    public UUID acceptedAccountId() {
        return acceptedAccountId;
    }

    public Instant initialDeliveryQueuedAt() {
        return initialDeliveryQueuedAt;
    }

    public void markInitialDeliveryQueued(Instant timestamp) {
        initialDeliveryQueuedAt = timestamp;
    }

    public void expire() {
        invitationStatus = "EXPIRED";
    }

    public void cancel() {
        invitationStatus = "CANCELLED";
    }

    public void renew(Instant newExpiry) {
        expiresAt = newExpiry;
    }

    public void accept(UUID accountId, Instant timestamp) {
        invitationStatus = "ACCEPTED";
        acceptedAccountId = accountId;
        acceptedAt = timestamp;
    }

    public AccountLifecycleViews.TeacherInvitation view(Instant now) {
        var effectiveStatus = "PENDING".equals(invitationStatus) && !expiresAt.isAfter(now)
                ? AccountLifecycleViews.TeacherInvitationStatus.EXPIRED
                : AccountLifecycleViews.TeacherInvitationStatus.valueOf(invitationStatus);
        return new AccountLifecycleViews.TeacherInvitation(id, email, effectiveStatus,
                "PENDING".equals(invitationStatus), createdAt, expiresAt, acceptedAt, acceptedAccountId);
    }
}
