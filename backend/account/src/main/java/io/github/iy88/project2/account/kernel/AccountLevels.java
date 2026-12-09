package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.security.access.AccessLevel;

public final class AccountLevels {
    private AccountLevels() {}

    // Disabled snapshots keep their role-derived level; callers must reject on accountStatus before using it.
    public static AccessLevel forIdentity(AccountSessionIdentity.Role role,
            AccountSessionIdentity.TeacherQualificationStatus teacherQualificationStatus) {
        if (role == AccountSessionIdentity.Role.ADMIN) {
            return AccessLevel.ADMIN;
        }
        if (role == AccountSessionIdentity.Role.TEACHER
                && teacherQualificationStatus == AccountSessionIdentity.TeacherQualificationStatus.APPROVED) {
            return AccessLevel.TEACHER;
        }
        if (teacherQualificationStatus == AccountSessionIdentity.TeacherQualificationStatus.PENDING) {
            return AccessLevel.PENDING_TEACHER;
        }
        return AccessLevel.STUDENT;
    }
}
