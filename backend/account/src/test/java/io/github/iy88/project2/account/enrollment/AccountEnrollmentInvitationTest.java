package io.github.iy88.project2.account.enrollment;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountInvitationEntity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.EntryContext;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.InvitationStatus;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.ResendCooldown;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountEmailCodes.InvitationState;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class AccountEnrollmentInvitationTest {
    private static final String TOKEN = "A".repeat(43);
    private static final UUID INVITATION = UUID.randomUUID();
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-07T12:10:00Z");
    private final AccountEmailCodes codes = mock(AccountEmailCodes.class);
    private AccountEnrollment enrollment;

    @BeforeEach
    void provideCodes() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("codes", codes);
        enrollment = new AccountEnrollment(mock(AccountLifecycleRepository.class), mock(TeacherApplications.class),
                beans.getBeanProvider(AccountEmailCodes.class),
                new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10)));
    }

    @Test
    void mapsRetainedTokenStateAndPurposeToThePublicInviteRole() {
        when(codes.invitationState(TOKEN))
                .thenReturn(Optional.of(new InvitationState("teacher@example.test", Purpose.INVITE_TEACHER,
                        INVITATION, EXPIRES_AT, false)));
        assertThat(enrollment.invitationStatus(TOKEN)).isEqualTo(new InvitationStatus("ACTIVE", Role.TEACHER));

        when(codes.invitationState(TOKEN))
                .thenReturn(Optional.of(new InvitationState("admin@example.test", Purpose.INVITE_ADMIN,
                        INVITATION, EXPIRES_AT, true)));
        assertThat(enrollment.invitationStatus(TOKEN)).isEqualTo(new InvitationStatus("EXPIRED", Role.ADMIN));

        when(codes.invitationState(TOKEN)).thenReturn(Optional.empty());
        assertThat(enrollment.invitationStatus(TOKEN)).isEqualTo(new InvitationStatus("INVALID", null));
    }

    @Test
    void rejectsATokenBoundResendAsAGenericInvitationFailure() {
        when(codes.entryNonce("entry", "csrf")).thenReturn("nonce");
        when(codes.resendExpiredInvitation(TOKEN, "recipient@example.test", "nonce", "127.0.0.1"))
                .thenReturn(false);

        assertThatThrownBy(() -> enrollment.resendInvitation(TOKEN, "recipient@example.test",
                new EntryContext("entry", "csrf", "127.0.0.1")))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("EMAIL_VERIFICATION_INVALID");
                });
    }

    @Test
    void returnsThePublishedCooldownWhenTheTokenBoundResendIsIssued() {
        when(codes.entryNonce("entry", "csrf")).thenReturn("nonce");
        when(codes.resendExpiredInvitation(eq(TOKEN), eq("recipient@example.test"), eq("nonce"),
                eq("127.0.0.1"))).thenReturn(true);

        assertThat(enrollment.resendInvitation(TOKEN, "recipient@example.test",
                new EntryContext("entry", "csrf", "127.0.0.1")))
                .isEqualTo(new ResendCooldown(AccountEmailCodes.RESEND_AFTER_SECONDS));
    }

    @Test
    void invitationRecordAndInitialTokenUseTheConfiguredLifetime() {
        var accounts = mock(AccountLifecycleRepository.class);
        var settings = new AccountVerificationSettings(Duration.ofDays(2), Duration.ofMinutes(15));
        var beans = new StaticListableBeanFactory();
        beans.addBean("codes", codes);
        enrollment = new AccountEnrollment(accounts, mock(TeacherApplications.class),
                beans.getBeanProvider(AccountEmailCodes.class), settings);
        UUID admin = UUID.randomUUID();
        String email = "teacher@example.test";
        when(accounts.requireAccount(admin, true)).thenReturn(new AccountEntity(admin, "admin@example.test", "Admin",
                "encoded", Role.ADMIN, AccountSessionIdentity.TeacherQualificationStatus.APPROVED, Instant.now()));
        when(accounts.accountByEmail(email, false)).thenReturn(Optional.empty());
        when(accounts.openInvitation(email, true)).thenReturn(Optional.empty());

        var result = enrollment.inviteTeacher(admin, email);

        var captured = ArgumentCaptor.forClass(AccountInvitationEntity.class);
        verify(accounts).create(captured.capture());
        var invitation = captured.getValue();
        assertThat(Duration.between(invitation.createdAt(), invitation.expiresAt()))
                .isEqualTo(settings.invitationTtl());
        verify(codes).initialInvitation(email, Purpose.INVITE_TEACHER, invitation.id(), invitation.expiresAt());
        assertThat(result.expiresAt()).isEqualTo(invitation.expiresAt());
    }
}
