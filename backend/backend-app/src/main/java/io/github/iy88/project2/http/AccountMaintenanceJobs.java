package io.github.iy88.project2.http;

import io.github.iy88.project2.account.AccountAvatarCleanup;
import io.github.iy88.project2.account.PendingAdminInvitations;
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
        avatarCleanup.cleanupOne();
    }

    @Scheduled(fixedDelay = 10_000)
    void enqueueAdminInvitation() {
        adminInvitations.enqueueOne();
    }
}
