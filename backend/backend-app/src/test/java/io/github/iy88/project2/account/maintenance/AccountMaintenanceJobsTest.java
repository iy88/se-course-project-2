package io.github.iy88.project2.account.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarCleanup;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AccountMaintenanceJobsTest {
    @Test
    void schedulerRoleCreatesMaintenanceJobsOnly() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(AccountMaintenanceJobs.class)
                .withBean(PendingAdminInvitations.class, () -> mock(PendingAdminInvitations.class))
                .withBean(AccountAvatarCleanup.class, () -> mock(AccountAvatarCleanup.class));
        runner.withPropertyValues("APP_ROLE=scheduler")
                .run(context -> assertThat(context).hasSingleBean(AccountMaintenanceJobs.class));
        runner.withPropertyValues("APP_ROLE=worker")
                .run(context -> assertThat(context).doesNotHaveBean(AccountMaintenanceJobs.class));
        runner.withPropertyValues("APP_ROLE=api")
                .run(context -> assertThat(context).doesNotHaveBean(AccountMaintenanceJobs.class));
    }

    @Test
    void jobsDelegateToPureDatabaseMaintenancePaths() {
        var invitations = mock(PendingAdminInvitations.class);
        var cleanup = mock(AccountAvatarCleanup.class);
        var jobs = new AccountMaintenanceJobs(invitations, cleanup);

        jobs.removeUnreferencedAvatar();
        jobs.enqueueAdminInvitation();

        verify(cleanup).cleanupOne();
        verify(invitations).enqueueOne();
        verifyNoMoreInteractions(invitations, cleanup);
    }
}
