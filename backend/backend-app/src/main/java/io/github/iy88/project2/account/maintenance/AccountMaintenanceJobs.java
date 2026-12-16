package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarCleanup;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class AccountMaintenanceJobs {
    private final PendingAdminInvitations adminInvitations;
    private final AccountAvatarCleanup avatarCleanup;

    AccountMaintenanceJobs(PendingAdminInvitations adminInvitations, AccountAvatarCleanup avatarCleanup) {
        this.adminInvitations = adminInvitations;
        this.avatarCleanup = avatarCleanup;
    }

    @Scheduled(fixedDelay = 10_000)
    void removeUnreferencedAvatar() {
        // Recovery for notifications lost while the application or broker was unavailable.
        avatarCleanup.cleanupOne();
    }

    @Scheduled(fixedDelay = 10_000)
    void enqueueAdminInvitation() {
        // Recovery for notifications lost while the application or PostgreSQL connection was down.
        adminInvitations.enqueueOne();
    }
}
