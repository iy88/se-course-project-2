package io.github.iy88.project2.account;

import io.github.iy88.project2.core.security.AccessLevel;
import java.util.UUID;

/**
 * The account data needed to build a session identity. The password hash is deliberately absent.
 */
record AccountRecord(UUID accountId, String email, String displayName, AccountSessionIdentity.Role role,
        AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus,
        AccountSessionIdentity.AccountStatus accountStatus, AccessLevel accessLevel, long revision,
        long credentialVersion) {}
