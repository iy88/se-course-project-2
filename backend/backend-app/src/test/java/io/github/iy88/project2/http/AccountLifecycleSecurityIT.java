package io.github.iy88.project2.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.AccountEmailCodes;
import io.github.iy88.project2.account.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.AccountSecurityAccounts;
import io.github.iy88.project2.core.async.DeliveryDisposition;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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
    void resetHasUniformResponsesAndIdempotentFailureAndSuccess() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var accepted = rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "real");
            assertThat(rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "real")).isEqualTo(accepted);
            var suppressed = rig.security.requestEntry(OTHER, Purpose.PASSWORD_RESET, NONCE, IP, "none");
            assertThat(suppressed.first()).isNotEqualTo(accepted.first());
            assertThat(suppressed.expiresAt()).isEqualTo(accepted.expiresAt());
            assertThat(rig.verifications()).isEqualTo(1);
            assertThatThrownBy(() -> rig.security.requestEntry(EMAIL, Purpose.PASSWORD_RESET, NONCE, IP, "other"))
                    .isInstanceOf(AccountRateLimited.class);
            assertThatThrownBy(() -> rig.security.requestEntry(OTHER, Purpose.PASSWORD_RESET, NONCE, IP, "none-2"))
                    .isInstanceOf(AccountRateLimited.class);
            rig.deliver(EMAIL);
            String code = rig.code(EMAIL);
            var denied = rig.security.reset(NONCE, IP, "bad", accepted.first(), wrong(code), PASSWORD);
            assertThat(denied.error()).isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.security.reset(NONCE, IP, "bad", accepted.first(), wrong(code), PASSWORD)).isEqualTo(denied);
            assertThat(rig.failedAttempts(accepted.first())).isEqualTo(1);
            assertThat(rig.security.reset(NONCE, IP, "valid", accepted.first(), code, PASSWORD).error()).isNull();
            assertThat(rig.security.reset(NONCE, IP, "valid", accepted.first(), code, PASSWORD).error()).isNull();
            assertThat(rig.port.currentPasswordMatches(fixture.id, PASSWORD)).isTrue();
            assertThat(rig.audits()).isEqualTo(1);
        }
    }

    @Test
    void pairedChangeCountsOnlyWrongSideAndConsumesTogether() throws Exception {
        try (var fixture = new SessionTestFixture()) {
            var rig = new Rig(fixture);
            var actor = new AccountSessionService.Actor(fixture.id, EMAIL, 1);
            var issued = rig.security.requestEmailChange(actor, OTHER, IP, "pair");
            rig.deliver(EMAIL);
            rig.deliver(OTHER);
            String oldCode = rig.code(EMAIL);
            String newCode = rig.code(OTHER);
            var outcome = rig.security.changeEmail(actor, OTHER, "bad-pair", issued.first(), oldCode,
                    issued.second(), wrong(newCode));
            assertThat(outcome.error()).isEqualTo(AccountSecurityFailures.BAD_CODE);
            assertThat(rig.failedAttempts(issued.first())).isZero();
            assertThat(rig.failedAttempts(issued.second())).isEqualTo(1);
            assertThat(rig.security.changeEmail(actor, OTHER, "good-pair", issued.first(), oldCode,
                    issued.second(), newCode).error()).isNull();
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
            this.fixture = fixture;
            port = new AccountSecurityTestPort(fixture.jdbc());
            var beans = new StaticListableBeanFactory();
            beans.addBean("securityAccounts", port);
            var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
            crypto = new AccountVerificationCrypto(key);
            store = new AccountVerificationStore(fixture.jdbc());
            var settings = fixture.settings();
            outbox = new AccountVerificationOutbox(fixture.jdbc());
            var revoker = new AccountSessionRevocation(fixture.guards(), fixture.redis, settings);
            security = new AccountLifecycleSecurity(beans.getBeanProvider(AccountSecurityAccounts.class), store,
                    crypto, outbox, fixture.redis, settings, fixture.service(fixture.redis, null), revoker,
                    fixture.transactions());
            delivery = new AccountVerificationDelivery(store, crypto, outbox, (recipient, subject, body) ->
                    inbox.put(recipient, body), fixture.clock, fixture.transactions(), LINKS);
        }

        void deliver(String email) {
            var id = fixture.jdbc().queryForObject(
                    "SELECT id FROM public.account_email_verification WHERE email_normalized=?", UUID.class, email);
            assertThat(fixture.jdbc().queryForObject("""
                    SELECT payload_ref FROM public.async_outbox WHERE event_or_task_id=? AND dispatch_no=1
                    """, String.class, id)).isEqualTo(id.toString());
            assertThat(delivery.deliver(id)).isEqualTo(DeliveryDisposition.PROCESSED);
        }

        String code(String email) {
            assertThat(inbox).containsKey(email);
            String message = inbox.get(email);
            return message.substring(message.length() - 6);
        }

        String token(String email) {
            assertThat(inbox).containsKey(email);
            String message = inbox.get(email);
            return message.substring(message.indexOf("?token=") + "?token=".length());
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
