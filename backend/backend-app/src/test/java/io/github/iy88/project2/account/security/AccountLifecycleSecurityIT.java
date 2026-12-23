package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;

import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.session.SessionGuardEntity;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountInvitationLinks;
import io.github.iy88.project2.account.verification.AccountVerificationDelivery;
import io.github.iy88.project2.smtp.MailDelivery.Result;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.RateLimited;

import io.github.iy88.project2.account.session.AccountSessionRevocation;
import io.github.iy88.project2.account.verification.AccountVerificationCrypto;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.account.verification.AccountVerificationRepository;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountLifecycleSecurityIT {
    private static final String EMAIL = "student@example.test";
    private static final String OTHER = "next@example.test";
    private static final String NONCE = "isolated-entry";
    private static final String IP = "127.0.0.10";
    private static final String PASSWORD = "synthetic-new-secret";

    @Test
    void passwordResetEnforcesIdempotencyExpiryFailureLimitsAndCleanup() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var accepted = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "real");
            assertThat(rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "real")).isEqualTo(accepted);
            var missing = rig.security.requestEntry(OTHER, Purpose.PASSWORD_RESET, NONCE, IP, "none");
            assertThat(missing.error()).isEqualTo(AccountSecurityFailures.NOT_REGISTERED);
            assertThat(rig.security.requestEntry(OTHER, Purpose.PASSWORD_RESET, NONCE, IP, "none"))
                    .isEqualTo(missing);
            assertThat(rig.verifications()).isEqualTo(1);
            assertThatThrownBy(() -> rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "other"))
                    .isInstanceOf(RateLimited.class);
            assertThatThrownBy(() -> rig.security.requestEntry(OTHER, Purpose.PASSWORD_RESET, NONCE, IP, "none-2"))
                    .isInstanceOf(RateLimited.class);
            rig.deliver(EMAIL);
            String code = rig.code(EMAIL);
            var denied = rig.security.reset(NONCE, IP, "bad", accepted.first(), wrong(code), PASSWORD);
            assertThat(denied.error()).isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.security.reset(NONCE, IP, "bad", accepted.first(), wrong(code), PASSWORD)).isEqualTo(denied);
            assertThat(rig.failedAttempts(accepted.first())).isEqualTo(1);
            assertThat(rig.security.reset("other-entry", IP, "wrong-entry", null, EMAIL, code, PASSWORD).error())
                    .isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.security.reset(NONCE, IP, "valid", null, EMAIL, code, PASSWORD).error()).isNull();
            assertThat(rig.security.reset(NONCE, IP, "valid", null, EMAIL, code, PASSWORD).error()).isNull();
            assertThat(rig.port.currentPasswordMatches(fixture.id, PASSWORD)).isTrue();
            assertThat(rig.audits()).isEqualTo(1);
            assertPasswordResetLimitsAndExpiry(fixture, rig);
            assertSecurityCleanup(fixture, rig);
        }
    }

    private static void assertPasswordResetLimitsAndExpiry(SessionTestFixture fixture, Rig rig) {
        var tx = new TransactionTemplate(fixture.transactions());
            String failedEmail = "failures@example.test";
            insertAccount(fixture, failedEmail);
            var failures = rig.security.requestEntry(failedEmail, Purpose.PASSWORD_RESET, "failure-entry", IP, "failures");
            for (int attempt = 0; attempt < 5; attempt++) {
                tx.executeWithoutResult(status -> rig.store.incrementFailures(failures.first(),
                        fixture.clock.instant()));
            }
            assertThat(rig.failedAttempts(failures.first())).isEqualTo(5);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT protected_code FROM public.account_email_verification WHERE id = ?
                    """, String.class, failures.first())).isNull();
            tx.executeWithoutResult(status -> rig.store.incrementFailures(failures.first(),
                    fixture.clock.instant()));
            assertThat(rig.failedAttempts(failures.first())).isEqualTo(5);

            String expiredEmail = "expired@example.test";
            UUID expiredAccount = insertAccount(fixture, expiredEmail);
            var expired = rig.security.requestEntry(expiredEmail, Purpose.PASSWORD_RESET, "expired-entry", IP, "issue");
            rig.deliver(expiredEmail);
            String expiredCode = rig.code(expiredEmail);
            assertThat(rig.security.reset("different-entry", IP, "wrong-entry", expired.first(), expiredCode, PASSWORD)
                    .error()).isEqualTo(AccountSecurityFailures.BAD_CODE);
            fixture.clock.tick(Duration.ofMinutes(11));
            assertThat(rig.security.reset("expired-entry", IP, "expired", expired.first(), expiredCode, PASSWORD).error())
                    .isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.port.currentPasswordMatches(expiredAccount, "not-used")).isTrue();
            assertThat(rig.audits()).isEqualTo(1);
    }

    private static void assertSecurityCleanup(SessionTestFixture fixture, Rig rig) {
        var tx = new TransactionTemplate(fixture.transactions());
            Instant now = fixture.clock.instant();
            tx.executeWithoutResult(status -> rig.store.remember("IDEMPOTENCY-IT", "OP", "expired",
                    "fingerprint-expired", AccountVerificationStore.Outcome.failure("SYNTHETIC"),
                    now.minusSeconds(2 * 86_400)));
            var expiredReplay = tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "expired",
                    "fingerprint-expired", now));
            assertThat(expiredReplay).isEmpty();
            tx.executeWithoutResult(status -> rig.store.remember("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-a", AccountVerificationStore.Outcome.failure("SYNTHETIC"), now));
            var activeReplay = tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-a", now));
            assertThat(activeReplay).isPresent();
            assertThatThrownBy(() -> tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-b", now))).isInstanceOfSatisfying(ApiFailure.class, failure ->
                            assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));

            UUID activeId = UUID.randomUUID();
            UUID staleId = UUID.randomUUID();
            tx.executeWithoutResult(status -> {
                rig.store.create(new AccountVerificationStore.Code(activeId, EMAIL, Purpose.PASSWORD_RESET,
                        "CLEANUP:active", null, fixture.id, 1L, null, null, null, "cleanup-active",
                        now.plusSeconds(600), 0), "protected", now);
                rig.store.create(new AccountVerificationStore.Code(staleId, EMAIL, Purpose.PASSWORD_RESET,
                        "CLEANUP:stale", null, fixture.id, 1L, null, null, null, "cleanup-stale",
                        now.plusSeconds(600), 0), "protected", now);
                rig.store.remember("CLEANUP", "OP", "expired-key", "fingerprint",
                        AccountVerificationStore.Outcome.success(), now.minusSeconds(2 * 86_400));
            });
            fixture.jdbc().update("UPDATE public.account_email_verification SET expires_at = ? WHERE id = ?",
                    Timestamp.from(now.minusSeconds(3_600)), activeId);
            fixture.jdbc().update("UPDATE public.account_email_verification SET expires_at = ? WHERE id = ?",
                    Timestamp.from(now.minusSeconds(2 * 86_400)), staleId);
            rig.store.cleanExpired(now, Duration.ofDays(1));
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT protected_code FROM public.account_email_verification WHERE id = ?
                    """, String.class, activeId)).isNull();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_email_verification WHERE id = ?
                    """, Integer.class, staleId)).isZero();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_security_request WHERE expires_at <= ?
                    """, Integer.class, Timestamp.from(now))).isZero();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_security_request WHERE request_scope = 'CLEANUP'
                    """, Integer.class)).isZero();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_security_request WHERE request_scope = 'IDEMPOTENCY-IT'
                    """, Integer.class)).isEqualTo(1);
    }

    @Test
    void registrationAndEmailChangeEnforceTtlConflictsRollbackAndPairing() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            Duration verificationTtl = Duration.ofMinutes(15);
            var rig = new Rig(fixture, Duration.ofDays(1), verificationTtl);
            Instant expected = fixture.clock.instant().plus(verificationTtl);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            UUID takenAccount = insertAccount(fixture, "taken-actor@example.test");
            insertAccount(fixture, "taken@example.test");
            var takenActor = new AccountSessionService.Actor(takenAccount, "taken-actor@example.test", 1);

            assertThat(rig.security.requestEntry(EMAIL, Purpose.REGISTER, NONCE, IP, null).error())
                    .isEqualTo(AccountSecurityFailures.IN_USE);
            assertThat(rig.security.requestEmailChange(takenActor, "taken@example.test", IP, "taken").error())
                    .isEqualTo(AccountSecurityFailures.IN_USE);
            assertThat(rig.verifications()).isZero();

            assertThat(rig.security.requestEntry("ttl-student@example.test", Purpose.REGISTER, "ttl-register", IP,
                    null).expiresAt()).isEqualTo(expected);
            insertAccount(fixture, "ttl-reset@example.test");
            assertThat(rig.security.requestEntry("ttl-reset@example.test", Purpose.PASSWORD_RESET, "ttl-reset", IP,
                    "ttl-reset").expiresAt()).isEqualTo(expected);

            var issued = rig.security.requestEmailChange(actor, OTHER, IP, "pair");
            assertThat(issued.expiresAt()).isEqualTo(expected);
            var recovered = rig.security.requestEmailChange(actor, OTHER, IP, "recover-pair");
            assertThat(recovered.first()).isEqualTo(issued.first());
            assertThat(recovered.second()).isEqualTo(issued.second());
            assertThat(recovered.retryAfter()).isEqualTo(rig.security.resendAfterSeconds(Purpose.EMAIL_CHANGE));
            assertThat(rig.verifications()).isEqualTo(4);
            assertThatThrownBy(() -> rig.security.requestEmailChange(actor, "different@example.test", IP, "other-pair"))
                    .isInstanceOf(io.github.iy88.project2.http.RateLimited.class);

            rig.deliver(EMAIL);
            rig.deliver(OTHER);
            String oldCode = rig.code(EMAIL);
            String newCode = rig.code(OTHER);
            var outcome = rig.security.changeEmail(actor, OTHER, "bad-pair", issued.first(), oldCode,
                    issued.second(), wrong(newCode));
            assertThat(outcome.error()).isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.failedAttempts(issued.first())).isZero();
            assertThat(rig.failedAttempts(issued.second())).isEqualTo(1);
            assertThat(rig.security.changeEmail(actor, OTHER, "good-pair", null, oldCode,
                    null, newCode).error()).isNull();
            assertThat(rig.port.findByEmail(OTHER)).hasValueSatisfying(a -> {
                assertThat(a.accountId()).isEqualTo(fixture.id);
                assertThat(a.credentialVersion()).isEqualTo(2);
            });
            assertThat(rig.audits()).isEqualTo(1);

            String registerEmail = "register@example.test";
            rig.security.requestEntry(registerEmail, Purpose.REGISTER, "register-entry", IP, null);
            rig.deliver(registerEmail);
            String registerCode = rig.code(registerEmail);
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeEntry(registerEmail, Purpose.REGISTER, null, "register-entry",
                        registerCode)).isTrue();
                t.setRollbackOnly();
            });
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeEntry(registerEmail, Purpose.REGISTER, null, "register-entry",
                        wrong(registerCode))).isFalse();
                t.setRollbackOnly();
            });
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT failed_attempts FROM public.account_email_verification
                    WHERE email_normalized = ?
                    """, Integer.class, registerEmail)).isEqualTo(1);
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeEntry(registerEmail, Purpose.REGISTER, null, "register-entry",
                            registerCode)).isTrue());
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeEntry(registerEmail, Purpose.REGISTER, null, "register-entry",
                            registerCode)).isFalse());
        }
    }

    @Test
    void passwordChangeRevokesEverySessionInTheSameTransaction() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            var now = fixture.clock.instant();
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(t -> {
                for (int i = 0; i < 2; i++) {
                    fixture.guards().insert(new SessionGuardEntity(UUID.randomUUID(), fixture.id,
                            EntryTokenCodec.digest("token" + i), EntryTokenCodec.digest("csrf" + i),
                            1, now, now.plusSeconds(3600)));
                }
            });
            assertThatThrownBy(() -> rig.security.changePassword(actor, "wrong", PASSWORD))
                    .isInstanceOf(ApiFailure.class);
            assertThat(fixture.count("session_revocation")).isZero();
            rig.security.changePassword(actor, "not-used", PASSWORD);
            assertThat(fixture.count("session_revocation")).isEqualTo(2);
            assertThat(rig.audits()).isEqualTo(1);
        }
    }

    @Test
    void smtpFailureQueuesSameRoundThenClearsCiphertextAfterDelivery() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var issued = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "retry");
            var attempts = new ArrayList<String>();
            var mailer = new AccountVerificationDelivery(rig.store, rig.crypto, rig.outbox,
                    (recipient, subject, body, beginSubmission) -> {
                        attempts.add(body);
                        if (attempts.size() == 1) {
                            return Result.NOT_SENT;
                        }
                        assertThat(beginSubmission.getAsBoolean()).isTrue();
                        return Result.ACCEPTED;
                    }, fixture.clock, fixture.transactions(), Rig.LINKS);
            assertThat(mailer.deliver(issued.first())).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(mailer.deliver(issued.first())).isEqualTo(DeliveryDisposition.DUPLICATE);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT COUNT(*) FROM public.async_outbox WHERE event_or_task_id=? AND dispatch_no=2
                    """, Integer.class, issued.first())).isEqualTo(1);
            fixture.clock.tick(Duration.ofSeconds(31));
            assertThat(mailer.deliver(issued.first())).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(attempts).hasSize(2).containsOnly(attempts.getFirst());
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT protected_code FROM public.account_email_verification WHERE id=?
                    """, String.class, issued.first())).isNull();
        }
    }

    @Test
    void invitationConsumptionAndResendHonorRoleRetentionAndConcurrency() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            assertInvitationRoleAndConcurrency(fixture, rig);
            assertExpiredInvitationResend(fixture, rig);
        }
    }

    private static void assertInvitationRoleAndConcurrency(SessionTestFixture fixture, Rig rig) throws Exception {
        var tx = new TransactionTemplate(fixture.transactions());
            String roleEmail = "teacher-role@example.test";
            UUID roleInvitation = UUID.randomUUID();
            tx.executeWithoutResult(t -> rig.security.initialInvitation(roleEmail, Purpose.INVITE_TEACHER,
                    roleInvitation, fixture.clock.instant().plusSeconds(120)));
            rig.deliver(roleEmail);
            assertThat(rig.inbox.get(roleEmail)).contains("https://learn.example.test/activate?token=");
            String roleToken = rig.token(roleEmail);
            var credential = rig.security.findInvitation(roleToken).orElseThrow();
            assertThat(credential.invitationId()).isEqualTo(roleInvitation);
            assertThat(credential.purpose()).isEqualTo(Purpose.INVITE_TEACHER);
            var wrongRole = new AccountEmailCodes.InvitationCredential(roleEmail, Purpose.INVITE_ADMIN, roleInvitation);
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeInvitation(wrongRole, NONCE, roleToken)).isFalse();
                assertThat(rig.security.consumeInvitation(credential, NONCE, roleToken)).isTrue();
                t.setRollbackOnly();
            });
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeInvitation(credential, "recipient-entry", roleToken)).isTrue());
            assertThat(rig.security.findInvitation(roleToken)).isEmpty();

            String concurrentEmail = "concurrent-invite@example.test";
            UUID concurrentInvitation = UUID.randomUUID();
            Instant concurrentExpiry = fixture.clock.instant().plus(Duration.ofDays(1));
            rig.port.invite(concurrentEmail, Purpose.INVITE_TEACHER, concurrentInvitation, concurrentExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(concurrentEmail, Purpose.INVITE_TEACHER,
                    concurrentInvitation, concurrentExpiry));
            rig.deliver(concurrentEmail);
            String concurrentToken = rig.token(concurrentEmail);
            var concurrentCredential = rig.security.findInvitation(concurrentToken).orElseThrow();
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    return tx.execute(status -> rig.security.consumeInvitation(concurrentCredential, NONCE,
                            concurrentToken));
                });
                var second = pool.submit(() -> {
                    start.await();
                    return tx.execute(status -> rig.security.consumeInvitation(concurrentCredential, "other-entry",
                            concurrentToken));
                });
                start.countDown();
                assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(true, false);
            }
            assertThat(rig.security.findInvitation(concurrentToken)).isEmpty();
    }

    private static void assertExpiredInvitationResend(SessionTestFixture fixture, Rig rig) {
        var tx = new TransactionTemplate(fixture.transactions());
            String retainedEmail = "retained@example.test";
            UUID retainedInvitation = UUID.randomUUID();
            Instant retainedExpiry = fixture.clock.instant().plus(Duration.ofMinutes(10));
            rig.port.invite(retainedEmail, Purpose.INVITE_TEACHER, retainedInvitation, retainedExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(retainedEmail, Purpose.INVITE_TEACHER,
                    retainedInvitation, retainedExpiry));
            rig.deliver(retainedEmail);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT expires_at FROM public.account_email_verification
                    WHERE invitation_id = ? AND consumed_at IS NULL AND revoked_at IS NULL
                    """, Timestamp.class, retainedInvitation).toInstant()).isEqualTo(retainedExpiry);
            String retainedToken = rig.token(retainedEmail);
            assertThat(rig.security.invitationState(retainedToken)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isFalse();
                assertThat(state.email()).isEqualTo(retainedEmail);
                assertThat(state.purpose()).isEqualTo(Purpose.INVITE_TEACHER);
                assertThat(state.invitationId()).isEqualTo(retainedInvitation);
            });

            fixture.clock.tick(Duration.ofMinutes(11));
            assertThat(rig.security.invitationState(retainedToken)).hasValueSatisfying(state ->
                    assertThat(state.expired()).isTrue());
            assertThat(rig.security.invitationState("A".repeat(43))).isEmpty();
            int deliveries = rig.verifications();
            assertThat(rig.security.resendExpiredInvitation(retainedToken, "someone@example.test", NONCE, IP)).isZero();
            assertThat(rig.verifications()).isEqualTo(deliveries);
            assertThat(rig.security.resendExpiredInvitation(retainedToken, "  RETAINED@Example.TEST  ", NONCE, IP))
                    .isPositive();
            assertThat(rig.verifications()).isEqualTo(deliveries + 1);
            assertThat(rig.security.invitationState(retainedToken)).isEmpty();
            rig.deliverLatest(retainedEmail);
            String replacementToken = rig.token(retainedEmail);
            assertThat(rig.security.invitationState(replacementToken)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isFalse();
                assertThat(state.invitationId()).isEqualTo(retainedInvitation);
            });
            var replacementCredential = rig.security.findInvitation(replacementToken).orElseThrow();
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeInvitation(replacementCredential, NONCE, replacementToken)).isTrue());
            assertThat(rig.security.invitationState(replacementToken)).isEmpty();

            String activeEmail = "active-invite@example.test";
            UUID activeInvitation = UUID.randomUUID();
            Instant activeExpiry = fixture.clock.instant().plus(Duration.ofDays(1));
            rig.port.invite(activeEmail, Purpose.INVITE_TEACHER, activeInvitation, activeExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(activeEmail, Purpose.INVITE_TEACHER,
                    activeInvitation, activeExpiry));
            rig.deliver(activeEmail);
            String activeToken = rig.token(activeEmail);
            deliveries = rig.verifications();
            assertThat(rig.security.resendExpiredInvitation(activeToken, activeEmail, NONCE, IP)).isZero();
            assertThat(rig.verifications()).isEqualTo(deliveries);

            String adminEmail = "admin-expired@example.test";
            UUID adminInvitation = UUID.randomUUID();
            Instant shortExpiry = fixture.clock.instant().plusSeconds(5);
            rig.port.invite(adminEmail, Purpose.INVITE_ADMIN, adminInvitation, shortExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(adminEmail, Purpose.INVITE_ADMIN,
                    adminInvitation, shortExpiry));
            rig.deliver(adminEmail);
            String adminToken = rig.token(adminEmail);
            fixture.clock.tick(Duration.ofSeconds(6));
            assertThat(rig.security.resendExpiredInvitation(adminToken, adminEmail, NONCE, IP)).isPositive();
            assertThat(rig.verifications()).isEqualTo(deliveries + 2);

            String registeredEmail = "registered-invite@example.test";
            UUID registeredInvitation = UUID.randomUUID();
            Instant registeredExpiry = fixture.clock.instant().plus(Duration.ofMinutes(1));
            rig.port.invite(registeredEmail, Purpose.INVITE_TEACHER, registeredInvitation, registeredExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(registeredEmail, Purpose.INVITE_TEACHER,
                    registeredInvitation, registeredExpiry));
            rig.deliver(registeredEmail);
            String registeredToken = rig.token(registeredEmail);
            fixture.clock.tick(Duration.ofMinutes(2));
            insertAccount(fixture, registeredEmail);
            assertThat(rig.security.invitationState(registeredToken)).isEmpty();
            int beforeRegisteredResend = rig.verifications();
            assertThat(rig.security.resendExpiredInvitation(registeredToken, registeredEmail, NONCE, IP)).isZero();
            assertThat(rig.verifications()).isEqualTo(beforeRegisteredResend);
    }

    private static UUID insertAccount(SessionTestFixture fixture, String email) {
        UUID id = UUID.randomUUID();
        fixture.jdbc().update("""
                INSERT INTO public.account
                (id,email_normalized,display_name,password_hash,email_verified_at,role,
                 teacher_qualification_status,account_status)
                VALUES (?,?,'Test account','not-used',now(),'STUDENT','NONE','ENABLED')
                """, id, email);
        return id;
    }

    private static String wrong(String code) {
        return code.equals("000000") ? "111111" : "000000";
    }

    private static final class Rig {
        private static final AccountInvitationLinks LINKS = AccountInvitationLinks.configured(
                "https://learn.example.test", "https://admin.example.test");
        private final SessionTestFixture fixture;
        private final AccountLifecycleSecurity security;
        private final AccountVerificationDelivery delivery;
        private final AccountVerificationOutbox outbox;
        private final AccountVerificationStore store;
        private final AccountVerificationCrypto crypto;
        private final AccountSecurityTestPort port;
        private final Map<String, String> inbox = new HashMap<>();

        Rig(SessionTestFixture fixture) {
            this(fixture, Duration.ofDays(1), Duration.ofMinutes(10));
        }

        Rig(SessionTestFixture fixture, Duration invitationTtl, Duration emailVerificationTtl) {
            this.fixture = fixture;
            port = new AccountSecurityTestPort(fixture.jdbc());
            var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
            crypto = new AccountVerificationCrypto(key);
            store = new AccountVerificationStore(fixture.bean(AccountVerificationRepository.class));
            var settings = fixture.settings();
            outbox = new AccountVerificationOutbox(fixture.bean(RuntimeStateStore.class),
                    fixture.bean(OutboxStore.class));
            var revoker = new AccountSessionRevocation(fixture.guards(), fixture.redis, settings);
            security = new AccountLifecycleSecurity(port, store, crypto, outbox, fixture.redis, settings,
                    new AccountVerificationSettings(invitationTtl, emailVerificationTtl, Duration.ofDays(1)),
                    AccountRateLimitSettings.from(RuntimeTestProperties.environment()),
                    fixture.service(fixture.redis, null), revoker, fixture.transactions());
            delivery = new AccountVerificationDelivery(store, crypto, outbox,
                    (recipient, subject, body, beginSubmission) -> {
                        assertThat(beginSubmission.getAsBoolean()).isTrue();
                        inbox.put(recipient, body);
                        return Result.ACCEPTED;
                    }, fixture.clock, fixture.transactions(), LINKS);
        }

        void deliver(String email) {
            deliver(fixture.jdbc().queryForObject(
                    "SELECT id FROM public.account_email_verification WHERE email_normalized=?", UUID.class, email));
        }

        void deliverLatest(String email) {
            deliver(fixture.jdbc().queryForObject("""
                    SELECT id FROM public.account_email_verification WHERE email_normalized=?
                      AND consumed_at IS NULL AND revoked_at IS NULL
                    ORDER BY expires_at DESC LIMIT 1
                    """, UUID.class, email));
        }

        private void deliver(UUID id) {
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT payload_ref FROM public.async_outbox WHERE event_or_task_id=? AND dispatch_no=1
                    """, String.class, id)).isEqualTo(id.toString());
            assertThat(delivery.deliver(id)).isEqualTo(DeliveryDisposition.PROCESSED);
        }

        String code(String email) {
            return mailValue(email, ">([0-9]{6})</p>");
        }

        String token(String email) {
            return mailValue(email, "[?]token=([A-Za-z0-9_-]{43})");
        }

        private String mailValue(String email, String pattern) {
            assertThat(inbox).containsKey(email);
            var match = java.util.regex.Pattern.compile(pattern).matcher(inbox.get(email));
            assertThat(match.find()).isTrue();
            return match.group(1);
        }

        Integer failedAttempts(UUID id) {
            return fixture.jdbc().queryForObject("SELECT failed_attempts FROM public.account_email_verification "
                    + "WHERE id=?", Integer.class, id);
        }

        Integer verifications() {
            return fixture.jdbc().queryForObject("SELECT count(*) FROM public.account_email_verification", Integer.class);
        }

        Integer audits() {
            return fixture.jdbc().queryForObject("SELECT count(*) FROM public.account_security_audit", Integer.class);
        }
    }
}
