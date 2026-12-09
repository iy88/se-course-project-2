package io.github.iy88.project2.account.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AdminInvitationConcurrencyIT {
    @Test
    void expiredStatusIsOnlyShownWhileTheOriginalInvitationCanBeRenewed() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            var enrollment = fixture.bean(AccountEnrollment.class);
            var invitation = enrollment.inviteTeacher(admin, "retention-status@example.test");
            String token = token(fixture, invitation.invitationId());
            var transactions = new TransactionTemplate(fixture.transactions());
            expire(fixture, invitation.invitationId(), fixture.clock.instant().minusSeconds(60));

            var view = transactions.execute(status -> fixture.bean(AccountLifecycleRepository.class)
                    .invitation(invitation.invitationId(), false).orElseThrow()
                    .view(fixture.clock.instant()));
            assertThat(view.cancellable()).isTrue();
            assertThat(fixture.bean(AccountEmailCodes.class).invitationState(token)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isTrue();
                assertThat(state.invitationId()).isEqualTo(invitation.invitationId());
            });

            expire(fixture, invitation.invitationId(), fixture.clock.instant().minus(Duration.ofDays(2)));
            assertThat(fixture.bean(AccountEmailCodes.class).invitationState(token)).isEmpty();
        }
    }

    @Test
    void expiredPendingInvitationCanBeCancelledAndCannotBeResent() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            var enrollment = fixture.bean(AccountEnrollment.class);
            var invitation = enrollment.inviteTeacher(admin, "cancel-expired@example.test");
            String token = token(fixture, invitation.invitationId());
            expire(fixture, invitation.invitationId(), fixture.clock.instant().minusSeconds(60));
            var security = fixture.bean(AccountEmailCodes.class);
            assertThat(security.invitationState(token)).isPresent();

            var transactions = new TransactionTemplate(fixture.transactions());
            var cancelled = transactions.execute(status ->
                    administration(fixture).cancelTeacherInvitation(admin, invitation.invitationId()));
            assertThat(cancelled.invitationStatus().name()).isEqualTo("CANCELLED");
            assertThat(cancelled.cancellable()).isFalse();
            assertThat(security.invitationState(token)).isEmpty();

            var entry = fixture.settings().entry().issue(fixture.clock.instant());
            long resendAfterSeconds = transactions.execute(status -> security.resendExpiredInvitation(token,
                    "cancel-expired@example.test", security.entryNonce(entry.cookie(), entry.csrf()),
                    "127.0.0.1"));
            assertThat(resendAfterSeconds).isZero();
        }
    }

    @Test
    void cancellationSerializesWithActivation() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            var enrollment = fixture.bean(AccountEnrollment.class);
            var invitation = enrollment.inviteTeacher(admin, "cancel-activation@example.test");
            String token = token(fixture, invitation.invitationId());
            var administration = administration(fixture);
            var entry = fixture.settings().entry().issue(fixture.clock.instant());
            var request = new AccountEnrollment.ActivationRequest(token, Role.TEACHER, "并发教师",
                    "concurrent-password");
            var activationEntry = new AccountEnrollment.EntryContext(entry.cookie(), entry.csrf(), "127.0.0.1");
            var start = new CountDownLatch(1);
            var transactions = new TransactionTemplate(fixture.transactions());

            try (var pool = Executors.newFixedThreadPool(2)) {
                var activation = pool.submit(() -> {
                    start.await();
                    try {
                        enrollment.activate(request, activationEntry);
                        return true;
                    } catch (AccountLifecycleFailure failure) {
                        assertThat(failure.code()).isEqualTo("EMAIL_VERIFICATION_INVALID");
                        return false;
                    }
                });
                var cancellation = pool.submit(() -> {
                    start.await();
                    try {
                        return transactions.execute(status -> {
                            administration.cancelTeacherInvitation(admin, invitation.invitationId());
                            return true;
                        });
                    } catch (AccountLifecycleFailure failure) {
                        assertThat(failure.code()).isEqualTo("INVITATION_NOT_PENDING");
                        return false;
                    }
                });
                start.countDown();
                boolean activated = activation.get(10, TimeUnit.SECONDS);
                boolean cancelled = cancellation.get(10, TimeUnit.SECONDS);
                assertThat(activated ^ cancelled).isTrue();
            }

            String status = fixture.jdbc().queryForObject("""
                    SELECT invitation_status FROM public.account_invitation WHERE id = ?
                    """, String.class, invitation.invitationId());
            if ("ACCEPTED".equals(status)) {
                assertThat(count(fixture, "account", "email_normalized", "cancel-activation@example.test"))
                        .isEqualTo(1);
                assertThat(fixture.bean(AccountEmailCodes.class).invitationState(token)).isEmpty();
            } else {
                assertThat(status).isEqualTo("CANCELLED");
                assertThat(count(fixture, "account", "email_normalized", "cancel-activation@example.test"))
                        .isZero();
                assertThat(fixture.bean(AccountEmailCodes.class).invitationState(token)).isEmpty();
                assertThat(activeVerificationCount(fixture, invitation.invitationId())).isZero();
            }
        }
    }

    @Test
    void cancellationWinsAgainstResendAndRevokesTheReplacementToken() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            var enrollment = fixture.bean(AccountEnrollment.class);
            var invitation = enrollment.inviteTeacher(admin, "cancel-resend@example.test");
            String token = token(fixture, invitation.invitationId());
            var past = fixture.clock.instant().minusSeconds(1);
            fixture.jdbc().update("UPDATE public.account_invitation SET created_at = ?, expires_at = ? WHERE id = ?",
                    Timestamp.from(past.minusSeconds(600)), Timestamp.from(past), invitation.invitationId());
            fixture.jdbc().update("""
                    UPDATE public.account_email_verification SET expires_at = ? WHERE invitation_id = ?
                    """, Timestamp.from(past), invitation.invitationId());
            var administration = administration(fixture);
            var security = fixture.bean(AccountEmailCodes.class);
            var entry = fixture.settings().entry().issue(fixture.clock.instant());
            var start = new CountDownLatch(1);
            var transactions = new TransactionTemplate(fixture.transactions());

            try (var pool = Executors.newFixedThreadPool(2)) {
                var resend = pool.submit(() -> {
                    start.await();
                    return transactions.execute(status -> security.resendExpiredInvitation(token,
                            "cancel-resend@example.test",
                            security.entryNonce(entry.cookie(), entry.csrf()), "127.0.0.1"));
                });
                var cancellation = pool.submit(() -> {
                    start.await();
                    return transactions.execute(status ->
                            administration.cancelTeacherInvitation(admin, invitation.invitationId()));
                });
                start.countDown();
                assertThat(resend.get(10, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(0);
                assertThat(cancellation.get(10, TimeUnit.SECONDS).invitationStatus().name()).isEqualTo("CANCELLED");
            }

            assertThat(fixture.jdbc().queryForObject("""
                    SELECT invitation_status FROM public.account_invitation WHERE id = ?
                    """, String.class, invitation.invitationId())).isEqualTo("CANCELLED");
            assertThat(activeVerificationCount(fixture, invitation.invitationId())).isZero();
            assertThat(security.invitationState(token)).isEmpty();
        }
    }

    private static AccountAdministration administration(SessionTestFixture fixture) {
        var security = fixture.bean(AccountEmailCodes.class);
        var codes = new StaticListableBeanFactory();
        codes.addBean("accountEmailCodes", security);
        var empty = new StaticListableBeanFactory();
        return new AccountAdministration(fixture.bean(AccountLifecycleRepository.class),
                mock(AdminAccountRepository.class), mock(AdminTeacherInvitationRepository.class),
                mock(AccountIdentityEvents.class),
                empty.getBeanProvider(AccountSessionRevoker.class),
                codes.getBeanProvider(AccountEmailCodes.class));
    }

    private static UUID insertAdmin(SessionTestFixture fixture) {
        UUID id = UUID.randomUUID();
        fixture.jdbc().update("""
                INSERT INTO public.account
                (id,email_normalized,display_name,password_hash,email_verified_at,role,
                 teacher_qualification_status,account_status)
                VALUES (?,'admin-cancel@example.test','并发管理员','not-used',now(),'ADMIN','APPROVED','ENABLED')
                """, id);
        return id;
    }

    private static String token(SessionTestFixture fixture, UUID invitationId) {
        var row = fixture.jdbc().queryForMap("""
                SELECT id, protected_code FROM public.account_email_verification
                WHERE invitation_id = ? AND consumed_at IS NULL AND revoked_at IS NULL
                ORDER BY expires_at DESC LIMIT 1
                """, invitationId);
        return fixture.crypto().unprotect((UUID) row.get("id"), (String) row.get("protected_code"));
    }

    private static int activeVerificationCount(SessionTestFixture fixture, UUID invitationId) {
        return fixture.jdbc().queryForObject("""
                SELECT count(*) FROM public.account_email_verification
                WHERE invitation_id = ? AND consumed_at IS NULL AND revoked_at IS NULL
                """, Integer.class, invitationId);
    }

    private static void expire(SessionTestFixture fixture, UUID invitationId, java.time.Instant expiresAt) {
        var timestamp = Timestamp.from(expiresAt);
        fixture.jdbc().update("""
                UPDATE public.account_invitation SET created_at = ?, expires_at = ? WHERE id = ?
                """, Timestamp.from(expiresAt.minusSeconds(60)), timestamp, invitationId);
        fixture.jdbc().update("""
                UPDATE public.account_email_verification SET expires_at = ? WHERE invitation_id = ?
                """, timestamp, invitationId);
    }

    private static int count(SessionTestFixture fixture, String table, String column, String value) {
        return fixture.jdbc().queryForObject("SELECT count(*) FROM public." + table + " WHERE " + column + " = ?",
                Integer.class, value);
    }
}
