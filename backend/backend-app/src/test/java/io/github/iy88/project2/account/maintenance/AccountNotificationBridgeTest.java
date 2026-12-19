package io.github.iy88.project2.account.maintenance;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarMessaging;
import io.github.iy88.project2.account.verification.AccountVerificationMessaging;
import io.github.iy88.project2.course.publication.CoursePublicationMessaging;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class AccountNotificationBridgeTest {
    @Test
    void outboxNotificationWakesCoursePublishingEvenWhenAccountPublishingFails() {
        AccountVerificationMessaging verification = mock(AccountVerificationMessaging.class);
        var avatar = mock(AccountAvatarMessaging.class);
        PendingAdminInvitations invitations = mock(PendingAdminInvitations.class);
        CoursePublicationMessaging course = mock(CoursePublicationMessaging.class);
        doThrow(new IllegalStateException("account failure")).when(verification).publishImmediately();
        try (var bridge = new AccountNotificationBridge(mock(DataSource.class), verification, avatar,
                invitations, course)) {
            bridge.outboxChanged();
        }
        verify(verification).publishImmediately();
        verify(avatar).publishImmediately();
        verify(course).publishImmediately();
    }

    @Test
    void catchUpKeepsEveryRecoveryPathIsolated() {
        AccountVerificationMessaging verification = mock(AccountVerificationMessaging.class);
        var avatar = mock(AccountAvatarMessaging.class);
        PendingAdminInvitations invitations = mock(PendingAdminInvitations.class);
        CoursePublicationMessaging course = mock(CoursePublicationMessaging.class);
        doThrow(new IllegalStateException("account failure")).when(verification).publishImmediately();
        doThrow(new IllegalStateException("invitation failure")).when(invitations).enqueueOne();
        try (var bridge = new AccountNotificationBridge(mock(DataSource.class), verification, avatar,
                invitations, course)) {
            bridge.catchUp();
        }
        verify(verification).publishImmediately();
        verify(invitations).enqueueOne();
        verify(avatar).publishImmediately();
        verify(course).publishImmediately();
    }

    @Test
    void committedOutboxNotificationWakesBothAccountPublishersIndependently() {
        var verification = mock(AccountVerificationMessaging.class);
        var avatar = mock(AccountAvatarMessaging.class);
        try (var bridge = new AccountNotificationBridge(mock(DataSource.class), verification, avatar,
                mock(PendingAdminInvitations.class), mock(CoursePublicationMessaging.class))) {
            bridge.outboxChanged();
            verify(verification).publishImmediately();
            verify(avatar).publishImmediately();

            doThrow(new IllegalStateException("verification unavailable")).when(verification).publishImmediately();
            bridge.outboxChanged();
            verify(avatar, org.mockito.Mockito.times(2)).publishImmediately();
        }
    }
}
