package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarMessaging;
import io.github.iy88.project2.account.verification.AccountVerificationMessaging;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

class AccountNotificationBridgeTest {

    @Test
    void committedOutboxNotificationWakesBothAccountPublishersIndependently() {
        var verification = mock(AccountVerificationMessaging.class);
        var avatar = mock(AccountAvatarMessaging.class);
        try (var bridge = new AccountNotificationBridge(mock(DataSource.class), verification, avatar,
                mock(PendingAdminInvitations.class))) {
            bridge.publishOutbox();
            verify(verification).publishImmediately();
            verify(avatar).publishImmediately();

            doThrow(new IllegalStateException("verification unavailable")).when(verification).publishImmediately();
            bridge.publishOutbox();
            verify(avatar, org.mockito.Mockito.times(2)).publishImmediately();
        }
    }
}
