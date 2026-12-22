package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountLevels;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaSummary;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;

import io.github.iy88.project2.account.quota.QuotaSnapshot;

import java.time.Instant;
import java.util.UUID;

record AdminAccountProjection(UUID id, String email, String displayName, Role role,
        TeacherQualificationStatus qualification, AccountStatus accountStatus, UUID avatarObjectId, long revision,
        Instant createdAt, Instant updatedAt, QuotaSnapshot quota) {
    AdminAccount adminView() {
        String accessLevel = accountStatus == AccountStatus.ENABLED
                ? AccountLevels.forIdentity(role, qualification).name() : "DISABLED";
        if (quota == null) {
            throw AccountLifecycleFailure.unavailable();
        }
        QuotaSummary summary = quota.summary();
        return new AdminAccount(id, email, displayName, role, qualification, accountStatus, accessLevel,
                avatarObjectId != null, revision, createdAt, updatedAt, summary, summary.policyRevision(),
                summary.globalResetEpoch(), summary.accountResetEpoch());
    }
}
