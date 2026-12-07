package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.UUID;

import io.github.iy88.project2.account.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;

record AdminAccountProjection(UUID id, String email, String displayName, Role role,
        TeacherQualificationStatus qualification, AccountStatus accountStatus, long revision, Instant createdAt,
        Instant updatedAt) {
    AdminAccount adminView() {
        String accessLevel = accountStatus == AccountStatus.ENABLED
                ? AccountLevels.forIdentity(role, qualification).name() : "DISABLED";
        return new AdminAccount(id, email, displayName, role, qualification, accountStatus, accessLevel, revision,
                createdAt, updatedAt);
    }
}
