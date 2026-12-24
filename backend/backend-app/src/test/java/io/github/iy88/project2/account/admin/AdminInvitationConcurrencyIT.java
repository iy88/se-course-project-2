package io.github.iy88.project2.account.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AdminInvitationConcurrencyIT {
    @Test
    void replayAppliesDisableThenEnableAndRejectsAnOlderRevision() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            var service = administration(fixture);
            var transactions = new TransactionTemplate(fixture.transactions());
            var actor = insertAdmin(fixture);
            var disable = new RecoveryChange(UUID.randomUUID(), RecoveryChange.Action.DISABLE, actor,
                    fixture.id, null, 1, fixture.clock.instant(),
                    new RecoveryChange.Decision(null, "ADMIN", "status change", null, null));
            var enable = new RecoveryChange(UUID.randomUUID(), RecoveryChange.Action.ENABLE, actor,
                    fixture.id, null, 2, fixture.clock.instant(),
                    new RecoveryChange.Decision(null, "ADMIN", "status change", null, null));
            var query = "SELECT account_status FROM account WHERE id = ?";
            transactions.executeWithoutResult(status -> service.restoreStatus(disable));
            assertThat(fixture.jdbc().queryForObject(query, String.class, fixture.id)).isEqualTo("DISABLED");
            transactions.executeWithoutResult(status -> service.restoreStatus(enable));
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    transactions.executeWithoutResult(status -> service.restoreStatus(disable)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(fixture.jdbc().queryForObject(query, String.class, fixture.id)).isEqualTo("ENABLED");
        }
    }

    @Test
    void invitationRetentionCancellationAndLockOrdering() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            assertExpiredInvitationRetentionAndCancellation(fixture, admin);
            assertResendDoesNotRenewWhenRetentionEnds(fixture, admin);
            assertCancellationAndResendFollowEmailLock(fixture, admin, true);
            assertCancellationAndResendFollowEmailLock(fixture, admin, false);
        }
    }

    @Test
    void activationAndCancellationSerializeUnderTheEmailLock() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            assertCancellationSerializesWithActivation(fixture, admin);
            assertActivationCommittedWhileCancellationWaits(fixture, admin);
            assertCancellationCommittedWhileActivationWaits(fixture, admin);
        }
    }

    @Test
    void reinvitationReplacesExpiredButReusesActiveInvitations() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID admin = insertAdmin(fixture);
            assertExpiredPendingInvitationReplaced(fixture, admin);
            assertUnexpiredPendingInvitationReused(fixture, admin);
            assertInvitationExpiringWhileWaitingIsReplaced(fixture, admin);
        }
    }

    private static void assertExpiredInvitationRetentionAndCancellation(SessionTestFixture fixture, UUID admin) throws Exception {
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

        var security = fixture.bean(AccountEmailCodes.class);
        var boundary = fixture.clock.instant().minus(Duration.ofDays(1));
        expire(fixture, invitation.invitationId(), boundary.plusSeconds(1));
        assertThat(security.invitationState(token)).isPresent();

        expire(fixture, invitation.invitationId(), boundary);
        assertThat(security.invitationState(token)).isEmpty();

        var entry = fixture.settings().entry().issue(fixture.clock.instant());
        String nonce = security.entryNonce(entry.cookie(), entry.csrf());
        assertThat(transactions.<Long>execute(status -> security.resendExpiredInvitation(token,
                "retention-status@example.test", nonce, "127.0.0.1"))).isZero();

        expire(fixture, invitation.invitationId(), boundary.plusSeconds(1));
        var cancelled = transactions.execute(status ->
                administration(fixture).cancelTeacherInvitation(admin, invitation.invitationId()));
        assertThat(cancelled.invitationStatus().name()).isEqualTo("CANCELLED");
        assertThat(cancelled.cancellable()).isFalse();
        assertThat(security.invitationState(token)).isEmpty();

        long resendAfterSeconds = transactions.execute(status -> security.resendExpiredInvitation(token,
                "retention-status@example.test", nonce, "127.0.0.1"));
        assertThat(resendAfterSeconds).isZero();
    }

    private static void assertCancellationSerializesWithActivation(SessionTestFixture fixture, UUID admin) throws Exception {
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

    private static void assertActivationCommittedWhileCancellationWaits(SessionTestFixture fixture, UUID admin) throws Exception {
        String email = "activate-before-cancel@example.test";
        UUID invitationId = fixture.bean(AccountEnrollment.class).inviteTeacher(admin, email).invitationId();
        var operations = operations(fixture, admin, invitationId);

        Runnable activation = () -> assertThat(operations.activation().get()).isEqualTo("TEACHER");
        assertThat(outcome(() -> withEmailLock(fixture, email, operations.cancellation(), activation)))
                .isEqualTo("INVITATION_NOT_PENDING");

        var invitation = fixture.jdbc().queryForMap("""
                SELECT invitation_status, accepted_at, accepted_account_id
                FROM public.account_invitation WHERE id = ?
                """, invitationId);
        var account = fixture.jdbc().queryForMap("""
                SELECT id, role, teacher_qualification_status FROM public.account
                WHERE email_normalized = ?
                """, email);
        assertThat(invitation.get("invitation_status")).isEqualTo("ACCEPTED");
        assertThat(invitation.get("accepted_at")).isNotNull();
        assertThat(account.get("id")).isEqualTo(invitation.get("accepted_account_id"));
        assertThat(account.get("role")).isEqualTo("TEACHER");
        assertThat(account.get("teacher_qualification_status")).isEqualTo("APPROVED");
        assertThat(count(fixture, "account", "email_normalized", email)).isEqualTo(1);
        assertThat(fixture.jdbc().queryForObject("""
                SELECT count(*) FROM public.teacher_qualification_application WHERE account_id = ?
                """, Integer.class, account.get("id"))).isEqualTo(1);
        var credential = fixture.jdbc().queryForMap("""
                SELECT consumed_at, revoked_at FROM public.account_email_verification
                WHERE invitation_id = ?
                """, invitationId);
        assertThat(credential.get("consumed_at")).isNotNull();
        assertThat(credential.get("revoked_at")).isNull();
        assertThat(activeVerificationCount(fixture, invitationId)).isZero();
    }

    private static void assertCancellationCommittedWhileActivationWaits(SessionTestFixture fixture, UUID admin) throws Exception {
        String email = "cancel-before-activate@example.test";
        UUID invitationId = fixture.bean(AccountEnrollment.class).inviteTeacher(admin, email).invitationId();
        var operations = operations(fixture, admin, invitationId);

        Runnable cancellation = () -> assertThat(operations.cancellation().get()).isEqualTo("CANCELLED");
        assertThat(outcome(() -> withEmailLock(fixture, email, operations.activation(), cancellation)))
                .isEqualTo("EMAIL_VERIFICATION_INVALID");

        assertThat(fixture.jdbc().queryForObject("""
                SELECT invitation_status FROM public.account_invitation WHERE id = ?
                """, String.class, invitationId)).isEqualTo("CANCELLED");
        assertThat(count(fixture, "account", "email_normalized", email)).isZero();
        var credential = fixture.jdbc().queryForMap("""
                SELECT consumed_at, revoked_at FROM public.account_email_verification
                WHERE invitation_id = ?
                """, invitationId);
        assertThat(credential.get("consumed_at")).isNull();
        assertThat(credential.get("revoked_at")).isNotNull();
        assertThat(activeVerificationCount(fixture, invitationId)).isZero();
    }

    private static void assertCancellationAndResendFollowEmailLock(SessionTestFixture fixture, UUID admin, boolean cancelFirst) throws Exception {
        String email = "cancel-resend-" + cancelFirst + "@example.test";
        var invitation = fixture.bean(AccountEnrollment.class).inviteTeacher(admin, email);
        UUID invitationId = invitation.invitationId();
        String original = token(fixture, invitationId);
        expire(fixture, invitationId, fixture.clock.instant().minusSeconds(1));
        var security = fixture.bean(AccountEmailCodes.class);
        var administration = administration(fixture);
        var entry = fixture.settings().entry().issue(fixture.clock.instant());
        String nonce = security.entryNonce(entry.cookie(), entry.csrf());
        Supplier<Long> resend = () -> security.resendExpiredInvitation(original, email, nonce, "127.0.0.1");
        Supplier<String> cancel =
                () -> administration.cancelTeacherInvitation(admin, invitationId).invitationStatus().name();
        int originalMail = queuedMail(fixture, invitationId);

        if (cancelFirst) {
            assertThat(withEmailLock(fixture, email, resend,
                    () -> assertThat(cancel.get()).isEqualTo("CANCELLED"))).isZero();
            assertThat(queuedMail(fixture, invitationId)).isEqualTo(originalMail);
        } else {
            var replacement = new CompletableFuture<String>();
            assertThat(withEmailLock(fixture, email, cancel, () -> {
                assertThat(resend.get()).isPositive();
                assertThat(queuedMail(fixture, invitationId)).isEqualTo(originalMail + 1);
                String issued = token(fixture, invitationId);
                assertThat(issued).isNotEqualTo(original);
                replacement.complete(issued);
            })).isEqualTo("CANCELLED");
            assertThat(security.invitationState(replacement.join())).isEmpty();
            assertThat(queuedMail(fixture, invitationId)).isEqualTo(originalMail + 1);
        }

        assertThat(fixture.jdbc().queryForObject("""
                SELECT invitation_status FROM public.account_invitation WHERE id = ?
                """, String.class, invitationId)).isEqualTo("CANCELLED");
        assertThat(activeVerificationCount(fixture, invitationId)).isZero();
        assertThat(security.invitationState(original)).isEmpty();
    }

    private static void assertResendDoesNotRenewWhenRetentionEnds(SessionTestFixture fixture, UUID admin) throws Exception {
        String email = "retention-lock@example.test";
        UUID invitationId = fixture.bean(AccountEnrollment.class).inviteTeacher(admin, email).invitationId();
        String original = token(fixture, invitationId);
        Instant expiresAt = fixture.clock.instant().minus(Duration.ofDays(1)).plusSeconds(1);
        expire(fixture, invitationId, expiresAt);
        var security = fixture.bean(AccountEmailCodes.class);
        var entry = fixture.settings().entry().issue(fixture.clock.instant());
        String nonce = security.entryNonce(entry.cookie(), entry.csrf());
        assertThat(security.invitationState(original)).isPresent();
        int originalMail = queuedMail(fixture, invitationId);

        assertThat(withEmailLock(fixture, email,
                () -> security.resendExpiredInvitation(original, email, nonce, "127.0.0.1"),
                () -> fixture.clock.tick(Duration.ofSeconds(1)))).isZero();

        assertThat(fixture.jdbc().queryForObject("""
                SELECT expires_at FROM public.account_invitation WHERE id = ?
                """, Timestamp.class, invitationId).toInstant()).isEqualTo(expiresAt);
        assertThat(queuedMail(fixture, invitationId)).isEqualTo(originalMail);
        assertThat(token(fixture, invitationId)).isEqualTo(original);
    }

    private static void assertExpiredPendingInvitationReplaced(SessionTestFixture fixture, UUID admin) throws Exception {
        var enrollment = fixture.bean(AccountEnrollment.class);
        String email = "reinvite-expired@example.test";
        UUID previous = enrollment.inviteTeacher(admin, email).invitationId();
        String original = token(fixture, previous);
        expire(fixture, previous, Instant.now().minusSeconds(1));

        var replacement = enrollment.inviteTeacher(admin, email);

        assertThat(replacement.invitationId()).isNotEqualTo(previous);
        assertThat(replacement.invitationStatus().name()).isEqualTo("PENDING");
        assertThat(fixture.jdbc().queryForObject("""
                SELECT invitation_status FROM public.account_invitation WHERE id = ?
                """, String.class, previous)).isEqualTo("EXPIRED");
        assertThat(fixture.jdbc().queryForObject("""
                SELECT count(*) FROM public.account_invitation
                WHERE email_normalized = ? AND invitation_status = 'PENDING'
                """, Integer.class, email)).isEqualTo(1);
        assertThat(activeVerificationCount(fixture, previous)).isZero();
        assertThat(fixture.bean(AccountEmailCodes.class).invitationState(original)).isEmpty();
        assertThat(queuedMail(fixture, replacement.invitationId())).isEqualTo(1);
        assertThat(queuedMail(fixture, previous)).isEqualTo(1);
    }

    private static void assertUnexpiredPendingInvitationReused(SessionTestFixture fixture, UUID admin) throws Exception {
        var enrollment = fixture.bean(AccountEnrollment.class);
        String email = "reinvite-unexpired@example.test";
        var invitation = enrollment.inviteTeacher(admin, email);
        var stored = fixture.jdbc().queryForMap("""
                SELECT created_at, expires_at FROM public.account_invitation WHERE id = ?
                """, invitation.invitationId());
        var repeated = enrollment.inviteTeacher(admin, email);

        assertThat(repeated.invitationId()).isEqualTo(invitation.invitationId());
        assertThat(repeated.email()).isEqualTo(invitation.email());
        assertThat(repeated.invitationStatus()).isEqualTo(invitation.invitationStatus());
        assertThat(repeated.cancellable()).isEqualTo(invitation.cancellable());
        assertThat(repeated.acceptedAt()).isEqualTo(invitation.acceptedAt());
        assertThat(repeated.acceptedAccountId()).isEqualTo(invitation.acceptedAccountId());
        // The first call can return nanoseconds; PostgreSQL stores microseconds.
        assertThat(repeated.createdAt()).isEqualTo(((Timestamp) stored.get("created_at")).toInstant());
        assertThat(repeated.expiresAt()).isEqualTo(((Timestamp) stored.get("expires_at")).toInstant());
        assertThat(queuedMail(fixture, invitation.invitationId())).isEqualTo(1);
    }

    private static void assertInvitationExpiringWhileWaitingIsReplaced(SessionTestFixture fixture, UUID admin) throws Exception {
        var enrollment = fixture.bean(AccountEnrollment.class);
        String email = "reinvite-lock@example.test";
        UUID previous = enrollment.inviteTeacher(admin, email).invitationId();
        Instant expiresAt = Instant.now().plusMillis(500);
        expire(fixture, previous, expiresAt);

        var replacement = withEmailLock(fixture, email,
                () -> enrollment.inviteTeacher(admin, email), () -> awaitInstant(expiresAt.plusMillis(100)));

        assertThat(replacement.invitationId()).isNotEqualTo(previous);
        assertThat(replacement.invitationStatus().name()).isEqualTo("PENDING");
        assertThat(fixture.jdbc().queryForObject("""
                SELECT invitation_status FROM public.account_invitation WHERE id = ?
                """, String.class, previous)).isEqualTo("EXPIRED");
    }

    private static <T> T withEmailLock(SessionTestFixture fixture, String email, Supplier<T> waitingOperation,
            Runnable beforeUnlock) throws Exception {
        var transactions = new TransactionTemplate(fixture.transactions());
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transactions.execute(owner -> {
                fixture.bean(AccountLifecycleRepository.class).lockEmail(email);
                var pid = new CompletableFuture<Integer>();
                var task = executor.submit(() -> transactions.execute(waiter -> {
                    pid.complete(fixture.jdbc().queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return waitingOperation.get();
                }));
                awaitBlockedSession(fixture, pid.orTimeout(10, TimeUnit.SECONDS).join());
                beforeUnlock.run();
                return task;
            });
            return waiting.get(10, TimeUnit.SECONDS);
        }
    }

    /** Both operations join the transaction of the caller, which must already hold the email lock. */
    private record InvitationOperations(Supplier<String> activation, Supplier<String> cancellation) { }

    private static InvitationOperations operations(SessionTestFixture fixture, UUID admin, UUID invitationId) {
        var enrollment = fixture.bean(AccountEnrollment.class);
        var administration = administration(fixture);
        var entry = fixture.settings().entry().issue(fixture.clock.instant());
        var request = new AccountEnrollment.ActivationRequest(token(fixture, invitationId), Role.TEACHER,
                "并发教师", "concurrent-password");
        var activationEntry = new AccountEnrollment.EntryContext(entry.cookie(), entry.csrf(), "127.0.0.1");
        return new InvitationOperations(
                () -> enrollment.activate(request, activationEntry).role().name(),
                () -> administration.cancelTeacherInvitation(admin, invitationId).invitationStatus().name());
    }

    /** The waiting operation rolls back on rejection, so its failure surfaces wrapped in the future. */
    private static String outcome(Callable<String> operation) throws Exception {
        try {
            return operation.call();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof AccountLifecycleFailure rejection) {
                return rejection.code();
            }
            throw failure;
        }
    }

    private static void awaitBlockedSession(SessionTestFixture fixture, int pid) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(fixture.jdbc().queryForObject(
                    "SELECT cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid))) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        throw new AssertionError("The waiting operation did not reach the PostgreSQL email lock");
    }

    private static int queuedMail(SessionTestFixture fixture, UUID invitationId) {
        return fixture.jdbc().queryForObject("""
                SELECT count(*) FROM public.async_outbox outbox
                JOIN public.account_email_verification verification ON verification.id = outbox.event_or_task_id
                WHERE verification.invitation_id = ?
                """, Integer.class, invitationId);
    }

    private static AccountAdministration administration(SessionTestFixture fixture) {
        return new AccountAdministration(fixture.bean(AccountLifecycleRepository.class),
                mock(AdminAccountRepository.class), mock(AdminTeacherInvitationRepository.class),
                mock(AccountIdentityEvents.class), mock(AccountSessionRevoker.class),
                fixture.bean(AccountEmailCodes.class));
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

    private static void awaitInstant(Instant instant) {
        long remaining;
        while ((remaining = Duration.between(Instant.now(), instant).toNanos()) > 0) {
            LockSupport.parkNanos(remaining);
        }
    }

    private static void expire(SessionTestFixture fixture, UUID invitationId, Instant expiresAt) {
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
