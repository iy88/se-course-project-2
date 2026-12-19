package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarMessaging;
import io.github.iy88.project2.account.verification.AccountVerificationMessaging;
import io.github.iy88.project2.course.publication.CoursePublicationMessaging;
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
    private final CoursePublicationMessaging coursePublication;
    private final PostgresNotificationListener listener;

    AccountNotificationBridge(DataSource dataSource, AccountVerificationMessaging verification,
            AccountAvatarMessaging avatarCleanup, PendingAdminInvitations adminInvitations,
            CoursePublicationMessaging coursePublication) {
        this.verification = verification;
        this.avatarCleanup = avatarCleanup;
        this.adminInvitations = adminInvitations;
        this.coursePublication = coursePublication;
        listener = new PostgresNotificationListener(dataSource, Map.of(
                PostgresNotificationChannels.OUTBOX, this::outboxChanged,
                PostgresNotificationChannels.ADMIN_INVITATION, adminInvitations::enqueueOne));
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        verification.startConsumer();
        avatarCleanup.startConsumer();
        listener.start();
        // Catch up work committed before the listener connected or while the process was down.
        catchUp();
    }

    void outboxChanged() {
        runIsolated("account outbox publish", verification::publishImmediately);
        runIsolated("avatar cleanup", avatarCleanup::publishImmediately);
        runIsolated("course outbox publish", coursePublication::publishImmediately);
    }

    void catchUp() {
        runIsolated("account verification catch-up", verification::publishImmediately);
        runIsolated("avatar cleanup", avatarCleanup::publishImmediately);
        runIsolated("admin invitation catch-up", adminInvitations::enqueueOne);
        runIsolated("course publication catch-up", coursePublication::publishImmediately);
    }

    private static void runIsolated(String action, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            LOGGER.warn("{} will retry from its recovery schedule", action);
        }
    }

    @Override
    public void close() {
        listener.close();
    }
}
