package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarMessaging;
import io.github.iy88.project2.account.verification.AccountVerificationMessaging;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;

import java.util.Map;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
final class AccountNotificationBridge implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountNotificationBridge.class);

    private final AccountVerificationMessaging verification;
    private final AccountAvatarMessaging avatarCleanup;
    private final PendingAdminInvitations adminInvitations;
    private final PostgresNotificationListener listener;

    AccountNotificationBridge(DataSource dataSource, AccountVerificationMessaging verification,
            AccountAvatarMessaging avatarCleanup, PendingAdminInvitations adminInvitations) {
        this.verification = verification;
        this.avatarCleanup = avatarCleanup;
        this.adminInvitations = adminInvitations;
        listener = new PostgresNotificationListener(dataSource, Map.of(
                PostgresNotificationChannels.OUTBOX, this::publishOutbox,
                PostgresNotificationChannels.ADMIN_INVITATION, adminInvitations::enqueueOne));
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        verification.startConsumer();
        avatarCleanup.startConsumer();
        listener.start();
        // Catch up work committed before the listener connected or while the process was down.
        catchUp("verification", verification::publishImmediately);
        catchUp("avatar cleanup", avatarCleanup::publishImmediately);
        catchUp("admin invitation", adminInvitations::enqueueOne);
    }

    void publishOutbox() {
        catchUp("verification", verification::publishImmediately);
        catchUp("avatar cleanup", avatarCleanup::publishImmediately);
    }

    private static void catchUp(String work, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            LOGGER.warn("Account {} catch-up will retry from the recovery schedule", work, failure);
        }
    }

    @Override
    public void close() {
        listener.close();
    }
}
