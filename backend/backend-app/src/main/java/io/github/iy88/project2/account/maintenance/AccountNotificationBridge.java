package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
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
    private final PendingAdminInvitations adminInvitations;
    private final PostgresNotificationListener listener;

    AccountNotificationBridge(DataSource dataSource, AccountVerificationMessaging verification,
            PendingAdminInvitations adminInvitations) {
        this.verification = verification;
        this.adminInvitations = adminInvitations;
        listener = new PostgresNotificationListener(dataSource, Map.of(
                PostgresNotificationChannels.OUTBOX, verification::publishImmediately,
                PostgresNotificationChannels.ADMIN_INVITATION, adminInvitations::enqueueOne));
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        verification.startConsumer();
        listener.start();
        // Catch up work committed before the listener connected or while the process was down.
        try {
            verification.publishImmediately();
            adminInvitations.enqueueOne();
        } catch (RuntimeException failure) {
            LOGGER.warn("Account notification catch-up will retry from the recovery schedule", failure);
        }
    }

    @Override
    public void close() {
        listener.close();
    }
}
