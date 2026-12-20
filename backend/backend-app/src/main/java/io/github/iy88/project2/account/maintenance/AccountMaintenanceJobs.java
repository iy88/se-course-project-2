package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarCleanup;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
class AccountMaintenanceJobs {
    private final PendingAdminInvitations adminInvitations;
    private final AccountAvatarCleanup avatarCleanup;

    AccountMaintenanceJobs(PendingAdminInvitations adminInvitations, AccountAvatarCleanup avatarCleanup) {
        this.adminInvitations = adminInvitations;
        this.avatarCleanup = avatarCleanup;
    }

    @Scheduled(fixedDelay = 10_000)
    void removeUnreferencedAvatar() {
        // Scheduled maintenance only re-dispatches durable cleanup tasks; the worker owns OSS deletion.
        avatarCleanup.cleanupOne();
    }

    @Scheduled(fixedDelay = 10_000)
    void enqueueAdminInvitation() {
        // Recovery for notifications lost while the application or PostgreSQL connection was down.
        adminInvitations.enqueueOne();
    }
}
