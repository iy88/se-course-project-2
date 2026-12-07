package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "account", schema = "public")
class AccountEntity {

    @Id
    private UUID id;

    @Column(name = "email_normalized")
    private String email;

    @Column(name = "display_name")
    private String displayName;

    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "role")
    private AccountSessionIdentity.Role role;

    @Enumerated(EnumType.STRING)
    @Column(name = "teacher_qualification_status")
    private AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_status")
    private AccountSessionIdentity.AccountStatus accountStatus;

    @Column(name = "revision")
    private long revision;

    @Column(name = "credential_version")
    private long credentialVersion;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "avatar_object_id")
    private UUID avatarObjectId;

    protected AccountEntity() {
    }

    AccountEntity(UUID id, String email, String displayName, String encodedPassword,
            AccountSessionIdentity.Role role, AccountSessionIdentity.TeacherQualificationStatus qualification,
            Instant timestamp) {
        this.id = id;
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = encodedPassword;
        this.role = role;
        this.teacherQualificationStatus = qualification;
        this.accountStatus = AccountSessionIdentity.AccountStatus.ENABLED;
        this.revision = 1;
        this.credentialVersion = 1;
        this.createdAt = timestamp;
        this.updatedAt = timestamp;
        this.emailVerifiedAt = timestamp;
    }

    UUID id() {
        return id;
    }

    String email() {
        return email;
    }

    AccountSessionIdentity.Role role() {
        return role;
    }

    AccountSessionIdentity.TeacherQualificationStatus qualification() {
        return teacherQualificationStatus;
    }

    AccountSessionIdentity.AccountStatus accountStatus() {
        return accountStatus;
    }

    boolean enabled() {
        return accountStatus == AccountSessionIdentity.AccountStatus.ENABLED;
    }

    long revision() {
        return revision;
    }

    UUID avatarObjectId() {
        return avatarObjectId;
    }

    AccountLifecycleViews.Summary summary() {
        return new AccountLifecycleViews.Summary(id, email, displayName, role, teacherQualificationStatus,
                accountStatus, AccountLevels.forIdentity(role, teacherQualificationStatus), revision, createdAt);
    }

    AccountLifecycleViews.AdminAccount adminView() {
        return new AccountLifecycleViews.AdminAccount(id, email, displayName, role, teacherQualificationStatus,
                accountStatus, enabled() ? AccountLevels.forIdentity(role, teacherQualificationStatus).name()
                        : "DISABLED", revision, createdAt, updatedAt);
    }

    AccountLifecycleViews.Profile profile() {
        return new AccountLifecycleViews.Profile(id, displayName, email, emailVerifiedAt, avatarObjectId != null,
                revision);
    }

    AccountLifecycleViews.Applicant applicant() {
        return new AccountLifecycleViews.Applicant(id, displayName, email);
    }

    AccountLifecycleViews.Decider decider() {
        return new AccountLifecycleViews.Decider(id, displayName, role);
    }

    AccountSecurityAccounts.CredentialState credentialState() {
        return new AccountSecurityAccounts.CredentialState(id, email, enabled(), emailVerifiedAt != null,
                credentialVersion);
    }

    boolean matches(String password) {
        return password != null && AccountPasswordHash.matches(password.toCharArray(), passwordHash);
    }

    void changePassword(String encodedPassword, Instant timestamp) {
        passwordHash = encodedPassword;
        credentialVersion++;
        revise(timestamp);
    }

    void changeEmail(String newEmail, Instant timestamp) {
        email = newEmail;
        emailVerifiedAt = timestamp;
        credentialVersion++;
        revise(timestamp);
    }

    void changeName(String name, Instant timestamp) {
        displayName = name;
        revise(timestamp);
    }

    void changeAvatar(UUID avatarId, Instant timestamp) {
        avatarObjectId = avatarId;
        revise(timestamp);
    }

    void changeStatus(AccountSessionIdentity.AccountStatus target, Instant timestamp) {
        accountStatus = target;
        if (!enabled()) {
            credentialVersion++;
        }
        revise(timestamp);
    }

    void changeQualification(AccountSessionIdentity.TeacherQualificationStatus target, Instant timestamp) {
        teacherQualificationStatus = target;
        if (target == AccountSessionIdentity.TeacherQualificationStatus.APPROVED) {
            role = AccountSessionIdentity.Role.TEACHER;
        }
        revise(timestamp);
    }

    private void revise(Instant timestamp) {
        updatedAt = timestamp;
        revision++;
    }

    LockedAccount lockedAccount() {
        return new LockedAccount(new AccountRecord(id, email, displayName, role, teacherQualificationStatus,
                accountStatus, revision, credentialVersion), passwordHash, emailVerifiedAt != null);
    }
}
