package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.UUID;

/**
 * The account data needed to build a session identity. The password hash is deliberately absent.
 */
public record AccountRecord(UUID accountId, String email, String displayName, AccountSessionIdentity.Role role,
        AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus,
        AccountSessionIdentity.AccountStatus accountStatus, AccessLevel accessLevel, long revision,
        long credentialVersion) {

    // JPQL selects only identity fields; it never loads the password hash for an identity refresh.
    public AccountRecord(UUID accountId, String email, String displayName, AccountSessionIdentity.Role role,
            AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus,
            AccountSessionIdentity.AccountStatus accountStatus, long revision, long credentialVersion) {
        this(accountId, email, displayName, role, teacherQualificationStatus, accountStatus,
                AccountLevels.forIdentity(role, teacherQualificationStatus), revision, credentialVersion);
    }
}
