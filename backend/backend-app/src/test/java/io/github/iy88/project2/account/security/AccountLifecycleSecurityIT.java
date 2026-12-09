package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.security.AccountSecurityAccounts;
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
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountLifecycleSecurityIT {
    private static final String EMAIL = "student@example.test";
    private static final String OTHER = "next@example.test";
    private static final String NONCE = "isolated-entry";
    private static final String IP = "127.0.0.10";
    private static final String PASSWORD = "synthetic-new-secret";

    @Test
    void resetDistinguishesMissingEmailAndKeepsIdempotentVerification() throws Exception {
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
        }
    }

    @Test
    void configuredEmailVerificationLifetimeAppliesToRegistrationResetAndEmailChange() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var verificationTtl = Duration.ofMinutes(15);
            var rig = new Rig(fixture, Duration.ofDays(1), verificationTtl);
            Instant expected = fixture.clock.instant().plus(verificationTtl);

            assertThat(rig.security.requestEntry("new-student@example.test", Purpose.REGISTER, NONCE, IP, null)
                    .expiresAt()).isEqualTo(expected);
            assertThat(rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "reset")
                    .expiresAt()).isEqualTo(expected);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            assertThat(rig.security.requestEmailChange(actor, OTHER, IP, "change").expiresAt())
                    .isEqualTo(expected);
        }
    }

    @Test
    void registeredEmailsRejectRegistrationAndEmailChangeBeforeIssuingCodes() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            fixture.jdbc().update("""
                    INSERT INTO public.account
                    (id,email_normalized,display_name,password_hash,email_verified_at,role,
                     teacher_qualification_status,account_status)
                    VALUES (?,?,'Other student','not-used',now(),'STUDENT','NONE','ENABLED')
                    """, UUID.randomUUID(), OTHER);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            assertThat(rig.security.requestEntry(EMAIL, Purpose.REGISTER, NONCE, IP, null).error())
                    .isEqualTo(AccountSecurityFailures.IN_USE);
            assertThat(rig.security.requestEmailChange(actor, OTHER, IP, "taken").error())
                    .isEqualTo(AccountSecurityFailures.IN_USE);
            assertThat(rig.verifications()).isZero();
        }
    }

    @Test
    void pairedChangeCountsOnlyWrongSideAndConsumesTogether() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            var issued = rig.security.requestEmailChange(actor, OTHER, IP, "pair");
            var recovered = rig.security.requestEmailChange(actor, OTHER, IP, "recover-pair");
            assertThat(recovered.first()).isEqualTo(issued.first());
            assertThat(recovered.second()).isEqualTo(issued.second());
            assertThat(recovered.retryAfter()).isEqualTo(rig.security.resendAfterSeconds(Purpose.EMAIL_CHANGE));
            assertThat(rig.verifications()).isEqualTo(2);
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
        }
    }

    @Test
    void registerConsumptionRollsBackButInvalidCodeAttemptPersists() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            rig.security.requestEntry(OTHER, Purpose.REGISTER, NONCE, IP, null);
            rig.deliver(OTHER);
            String code = rig.code(OTHER);
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeEntry(OTHER, Purpose.REGISTER, null, NONCE, code)).isTrue();
                t.setRollbackOnly();
            });
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeEntry(OTHER, Purpose.REGISTER, null, NONCE, wrong(code))).isFalse();
                t.setRollbackOnly();
            });
            assertThat(fixture.jdbc().queryForObject("SELECT failed_attempts FROM public.account_email_verification",
                    Integer.class)).isEqualTo(1);
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeEntry(OTHER, Purpose.REGISTER, null, NONCE, code)).isTrue());
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeEntry(OTHER, Purpose.REGISTER, null, NONCE, code)).isFalse());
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
                    (recipient, subject, body) -> {
                        attempts.add(body);
                        if (attempts.size() == 1) {
                            throw new IllegalStateException("Synthetic transport failure");
                        }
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
    void teacherLinkIsRoleBoundAndConsumptionRollsBackWithTheAccountTransaction() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, fixture.clock.instant().plusSeconds(120)));
            rig.deliver(OTHER);
            assertThat(rig.inbox.get(OTHER)).contains("https://learn.example.test/activate?token=");
            String token = rig.token(OTHER);
            var credential = rig.security.findInvitation(token).orElseThrow();
            assertThat(credential.invitationId()).isEqualTo(invitation);
            assertThat(credential.purpose()).isEqualTo(Purpose.INVITE_TEACHER);
            var wrongRole = new AccountEmailCodes.InvitationCredential(OTHER, Purpose.INVITE_ADMIN, invitation);
            tx.executeWithoutResult(t -> {
                assertThat(rig.security.consumeInvitation(wrongRole, NONCE, token)).isFalse();
                assertThat(rig.security.consumeInvitation(credential, NONCE, token)).isTrue();
                t.setRollbackOnly();
            });
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeInvitation(credential, "recipient-entry", token)).isTrue());
            assertThat(rig.security.findInvitation(token)).isEmpty();
        }
    }

    @Test
    void adminResendReplacesTheLinkAndRecipientCanOpenInAnotherBrowser() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plusSeconds(120);
            rig.port.invite(OTHER, Purpose.INVITE_ADMIN, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_ADMIN,
                    invitation, expires));
            rig.deliver(OTHER);
            String oldToken = rig.token(OTHER);
            var issued = rig.security.requestEntry(OTHER, Purpose.INVITE_ADMIN, "request-entry", IP, null);
            assertThat(rig.security.findInvitation(oldToken)).isEmpty();
            assertThat(rig.delivery.deliver(issued.first())).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(rig.inbox.get(OTHER)).contains("https://admin.example.test/activate?token=");
            String token = rig.token(OTHER);
            assertThat(token).isNotEqualTo(oldToken);
            var credential = rig.security.findInvitation(token).orElseThrow();
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeInvitation(credential, "different-entry", token)).isTrue());
            assertThat(rig.security.findInvitation(token)).isEmpty();
        }
    }

    @Test
    void invitationStatusRetainsExpiredRowsButHidesConsumedAndRevokedOnes() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            assertThat(rig.security.invitationState("A".repeat(43))).isEmpty();

            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofMinutes(10));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT expires_at FROM public.account_email_verification
                    WHERE invitation_id = ? AND consumed_at IS NULL AND revoked_at IS NULL
                    """, Timestamp.class, invitation).toInstant()).isEqualTo(expires);
            String token = rig.token(OTHER);
            assertThat(rig.security.invitationState(token)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isFalse();
                assertThat(state.email()).isEqualTo(OTHER);
                assertThat(state.purpose()).isEqualTo(Purpose.INVITE_TEACHER);
                assertThat(state.invitationId()).isEqualTo(invitation);
            });

            fixture.clock.tick(Duration.ofMinutes(11));
            assertThat(rig.security.invitationState(token)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isTrue();
                assertThat(state.purpose()).isEqualTo(Purpose.INVITE_TEACHER);
            });

            var replacement = UUID.randomUUID();
            Instant replacementExpiry = fixture.clock.instant().plus(Duration.ofDays(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, replacement, replacementExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    replacement, replacementExpiry));
            assertThat(rig.security.invitationState(token)).isEmpty();
            rig.deliverLatest(OTHER);
            String replacementToken = rig.token(OTHER);
            var credential = rig.security.findInvitation(replacementToken).orElseThrow();
            tx.executeWithoutResult(t ->
                    assertThat(rig.security.consumeInvitation(credential, NONCE, replacementToken)).isTrue());
            assertThat(rig.security.invitationState(replacementToken)).isEmpty();
        }
    }

    @Test
    void expiredInvitationCanBeResentWithinRetentionAndReplacesItsToken() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofMinutes(10));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            String oldToken = rig.token(OTHER);
            fixture.clock.tick(Duration.ofMinutes(11));

            int deliveries = rig.verifications();
            assertThat(rig.security.resendExpiredInvitation(oldToken, "someone@example.test", NONCE, IP)).isZero();
            assertThat(rig.verifications()).isEqualTo(deliveries);
            assertThat(rig.security.invitationState(oldToken)).hasValueSatisfying(state ->
                    assertThat(state.expired()).isTrue());

            assertThat(rig.security.resendExpiredInvitation(oldToken, "  NEXT@Example.TEST  ", NONCE, IP))
                    .isPositive();
            assertThat(rig.verifications()).isEqualTo(deliveries + 1);
            assertThat(rig.security.invitationState(oldToken)).isEmpty();

            rig.deliverLatest(OTHER);
            String replacement = rig.token(OTHER);
            assertThat(rig.security.invitationState(replacement)).hasValueSatisfying(state -> {
                assertThat(state.expired()).isFalse();
                assertThat(state.invitationId()).isEqualTo(invitation);
            });
        }
    }

    @Test
    void resendRejectsActiveTokensAndAcceptsNaturallyExpiredTeacherAndAdminInvitations() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var activeInvitation = UUID.randomUUID();
            Instant activeExpiry = fixture.clock.instant().plus(Duration.ofDays(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, activeInvitation, activeExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    activeInvitation, activeExpiry));
            rig.deliver(OTHER);
            String activeToken = rig.token(OTHER);
            int deliveries = rig.verifications();
            assertThat(rig.security.resendExpiredInvitation(activeToken, OTHER, NONCE, IP)).isZero();
            assertThat(rig.verifications()).isEqualTo(deliveries);

            String expiredEmail = "expired-invite@example.test";
            var expiredInvitation = UUID.randomUUID();
            Instant shortExpiry = fixture.clock.instant().plusSeconds(5);
            rig.port.invite(expiredEmail, Purpose.INVITE_ADMIN, expiredInvitation, shortExpiry);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(expiredEmail, Purpose.INVITE_ADMIN,
                    expiredInvitation, shortExpiry));
            rig.deliver(expiredEmail);
            String expiredToken = rig.token(expiredEmail);
            fixture.clock.tick(Duration.ofSeconds(6));
            assertThat(rig.security.resendExpiredInvitation(expiredToken, expiredEmail, NONCE, IP)).isPositive();
            assertThat(rig.verifications()).isEqualTo(deliveries + 2);
        }
    }

    @Test
    void resendWindowEndsWithRetainedVerificationCleanup() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofMinutes(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            String token = rig.token(OTHER);
            fixture.clock.tick(Duration.ofDays(1).plusMinutes(2));

            assertThat(rig.security.resendExpiredInvitation(token, OTHER, NONCE, IP)).isZero();
            assertThat(rig.security.invitationState(token)).isEmpty();
        }
    }

    @Test
    void registeredRecipientDoesNotOfferAnInvitationResend() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofMinutes(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            String token = rig.token(OTHER);
            fixture.clock.tick(Duration.ofMinutes(2));
            fixture.jdbc().update("""
                    INSERT INTO public.account
                    (id,email_normalized,display_name,password_hash,email_verified_at,role,
                     teacher_qualification_status,account_status)
                    VALUES (?,?,'Registered recipient','not-used',now(),'STUDENT','NONE','ENABLED')
                    """, UUID.randomUUID(), OTHER);

            assertThat(rig.security.invitationState(token)).isEmpty();
            assertThat(rig.security.resendExpiredInvitation(token, OTHER, NONCE, IP)).isZero();
        }
    }

    @Test
    void cancelledInvitationIsNeitherResendableNorOfferedForResend() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofMinutes(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            String token = rig.token(OTHER);
            fixture.clock.tick(Duration.ofMinutes(2));
            rig.port.cancel(invitation);

            assertThat(rig.security.invitationState(token)).isEmpty();
            assertThat(rig.security.resendExpiredInvitation(token, OTHER, NONCE, IP)).isZero();
        }
    }

    @Test
    void rejectsExpiredOrWrongEntryProofAndPreservesTheCurrentCredential() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var issued = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "issue");
            rig.deliver(EMAIL);
            String code = rig.code(EMAIL);
            assertThat(rig.security.reset("different-entry", IP, "wrong-entry", issued.first(), code, PASSWORD).error())
                    .isEqualTo(AccountSecurityFailures.BAD_CODE);
            fixture.clock.tick(Duration.ofMinutes(11));
            assertThat(rig.security.reset(NONCE, IP, "expired", issued.first(), code, PASSWORD).error())
                    .isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.port.currentPasswordMatches(fixture.id, "not-used")).isTrue();
            assertThat(rig.audits()).isZero();
        }
    }

    @Test
    void failedAttemptsStopAtFiveAndClearProtectedCodeOnTheFifth() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var issued = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "failures");
            var tx = new TransactionTemplate(fixture.transactions());
            for (int attempt = 0; attempt < 5; attempt++) {
                tx.executeWithoutResult(status -> rig.store.incrementFailures(issued.first(),
                        fixture.clock.instant()));
            }
            assertThat(rig.failedAttempts(issued.first())).isEqualTo(5);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT protected_code FROM public.account_email_verification WHERE id = ?
                    """, String.class, issued.first())).isNull();
            tx.executeWithoutResult(status -> rig.store.incrementFailures(issued.first(),
                    fixture.clock.instant()));
            assertThat(rig.failedAttempts(issued.first())).isEqualTo(5);
        }
    }

    @Test
    void conditionalConsumeLosingTheRowUpdateReturnsTheGenericVerificationFailure() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var issued = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "consume-once");
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(status -> rig.store.consume(issued.first(), null, fixture.clock.instant()));
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> rig.store.consume(issued.first(), null,
                    fixture.clock.instant()))).isInstanceOfSatisfying(ApiFailure.class, failure ->
                            assertThat(failure.code()).isEqualTo(AccountSecurityFailures.BAD_CODE));
        }
    }

    @Test
    void idempotencyReplayDeletesExpiredRowsAndRejectsFingerprintConflicts() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            Instant now = fixture.clock.instant();
            var tx = new TransactionTemplate(fixture.transactions());
            tx.executeWithoutResult(status -> rig.store.remember("IDEMPOTENCY-IT", "OP", "expired",
                    "fingerprint-expired", AccountVerificationStore.Outcome.failure("SYNTHETIC"),
                    now.minusSeconds(2 * 86_400)));
            var expired = tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "expired",
                    "fingerprint-expired", now));
            assertThat(expired).isEmpty();
            tx.executeWithoutResult(status -> rig.store.remember("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-a", AccountVerificationStore.Outcome.failure("SYNTHETIC"), now));
            var active = tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-a", now));
            assertThat(active).isPresent();
            assertThatThrownBy(() -> tx.execute(status -> rig.store.replay("IDEMPOTENCY-IT", "OP", "active",
                    "fingerprint-b", now))).isInstanceOfSatisfying(ApiFailure.class, failure ->
                            assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));
        }
    }

    @Test
    void cleanupClearsProtectedCodesAndDeletesExpiredRequestAndVerificationRows() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            Instant now = fixture.clock.instant();
            UUID activeId = UUID.randomUUID();
            UUID staleId = UUID.randomUUID();
            var tx = new TransactionTemplate(fixture.transactions());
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
            rig.store.cleanExpired(now, new AccountVerificationSettings(Duration.ofDays(1),
                    Duration.ofMinutes(10)).expiredVerificationRetention());
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT protected_code FROM public.account_email_verification WHERE id = ?
                    """, String.class, activeId)).isNull();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_email_verification WHERE id = ?
                    """, Integer.class, staleId)).isZero();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT count(*) FROM public.account_security_request
                    """, Integer.class)).isZero();
        }
    }

    @Test
    void claimDeliveryIsAtomicAcrossConcurrentTransactions() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var issued = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "claim");
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    return rig.store.claimDelivery(issued.first(), fixture.clock.instant(), UUID.randomUUID());
                });
                var second = pool.submit(() -> {
                    start.await();
                    return rig.store.claimDelivery(issued.first(), fixture.clock.instant(), UUID.randomUUID());
                });
                start.countDown();
                var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
                assertThat(results).filteredOn(java.util.Optional::isPresent).hasSize(1);
                assertThat(results).filteredOn(java.util.Optional::isEmpty).hasSize(1);
            }
            assertThat(rig.store.deliveryInFlight(issued.first(), fixture.clock.instant())).isTrue();
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT delivery_attempts FROM public.account_email_verification WHERE id = ?
                    """, Integer.class, issued.first())).isEqualTo(1);
        }
    }

    @Test
    void consumesTheSameInvitationTokenOnlyOnceAcrossConcurrentTransactions() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var tx = new TransactionTemplate(fixture.transactions());
            var invitation = UUID.randomUUID();
            Instant expires = fixture.clock.instant().plus(Duration.ofDays(1));
            rig.port.invite(OTHER, Purpose.INVITE_TEACHER, invitation, expires);
            tx.executeWithoutResult(t -> rig.security.initialInvitation(OTHER, Purpose.INVITE_TEACHER,
                    invitation, expires));
            rig.deliver(OTHER);
            String token = rig.token(OTHER);
            var credential = rig.security.findInvitation(token).orElseThrow();
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    return tx.execute(status -> rig.security.consumeInvitation(credential, NONCE, token));
                });
                var second = pool.submit(() -> {
                    start.await();
                    return tx.execute(status -> rig.security.consumeInvitation(credential, "other-entry", token));
                });
                start.countDown();
                assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(true, false);
            }
            assertThat(rig.security.findInvitation(token)).isEmpty();
        }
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
            var beans = new StaticListableBeanFactory();
            beans.addBean("securityAccounts", port);
            var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
            crypto = new AccountVerificationCrypto(key);
            store = new AccountVerificationStore(fixture.bean(AccountVerificationRepository.class));
            var settings = fixture.settings();
            outbox = new AccountVerificationOutbox(fixture.bean(RuntimeStateStore.class),
                    fixture.bean(OutboxStore.class));
            var revoker = new AccountSessionRevocation(fixture.guards(), fixture.redis, settings);
            security = new AccountLifecycleSecurity(beans.getBeanProvider(AccountSecurityAccounts.class), store,
                    crypto, outbox, fixture.redis, settings,
                    new AccountVerificationSettings(invitationTtl, emailVerificationTtl),
                    AccountRateLimitSettings.defaults(),
                    fixture.service(fixture.redis, null), revoker, fixture.transactions());
            delivery = new AccountVerificationDelivery(store, crypto, outbox, (recipient, subject, body) ->
                    inbox.put(recipient, body), fixture.clock, fixture.transactions(), LINKS);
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
