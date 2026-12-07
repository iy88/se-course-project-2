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

    protected AccountEntity() {
    }

    LockedAccount lockedAccount() {
        return new LockedAccount(new AccountRecord(id, email, displayName, role, teacherQualificationStatus,
                accountStatus, revision, credentialVersion), passwordHash, emailVerifiedAt != null);
    }
}
