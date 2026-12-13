package io.github.iy88.project2.account.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountInvitationLinks;
import io.github.iy88.project2.account.verification.AccountVerificationDelivery;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.smtp.MailDelivery;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountDeliveryLeaseIT {
    private static final String EMAIL = "delivery-lease@example.test";
    private static final String NONCE = "delivery-lease-entry";
    private static final String IP = "127.0.0.10";
    private static final AccountInvitationLinks LINKS = AccountInvitationLinks.configured(
            "https://learn.example.test", "https://admin.example.test");

    @ParameterizedTest
    @ValueSource(ints = {59, 60, 61})
    void failedSendIsRetriedWhenTheClaimLeaseRunsOut(int sendSeconds) throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var mailer = delivery(fixture, (recipient, subject, body) -> {
                fixture.clock.tick(Duration.ofSeconds(sendSeconds));
                throw new IllegalStateException("Synthetic slow transport failure");
            });

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.PROCESSED);

            var row = delivery(fixture, verification);
            assertThat(row.attempts()).isEqualTo(1);
            assertThat(row.claim()).isNull();
            assertThat(row.lease()).isNull();
            assertThat(row.deliveredAt()).isNull();
            assertThat(row.protectedCode()).isNotNull();
            assertThat(row.nextDeliveryAt()).isEqualTo(fixture.clock.instant().plusSeconds(30));
            assertThat(retries(fixture, verification)).isEqualTo(1);
        }
    }

    @Test
    void theRetryAfterAnExpiredLeaseSendsTheSameCode() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var bodies = new ArrayList<String>();
            var stalled = delivery(fixture, (recipient, subject, body) -> {
                bodies.add(body);
                fixture.clock.tick(Duration.ofSeconds(61));
                throw new IllegalStateException("Synthetic slow transport failure");
            });
            var retried = delivery(fixture, (recipient, subject, body) -> bodies.add(body));

            assertThat(stalled.deliver(verification)).isEqualTo(DeliveryDisposition.PROCESSED);
            fixture.clock.tick(Duration.ofSeconds(31));
            assertThat(retried.deliver(verification)).isEqualTo(DeliveryDisposition.PROCESSED);

            assertThat(bodies).hasSize(2);
            assertThat(bodies.get(1)).isEqualTo(bodies.getFirst());
            var row = delivery(fixture, verification);
            assertThat(row.attempts()).isEqualTo(2);
            assertThat(row.deliveredAt()).isEqualTo(fixture.clock.instant());
            assertThat(row.protectedCode()).isNull();
            assertThat(retries(fixture, verification)).isEqualTo(1);
        }
    }

    @Test
    void acceptedSendAfterTheLeaseRunsOutIsStillRecorded() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var mailer = delivery(fixture, (recipient, subject, body) ->
                    fixture.clock.tick(Duration.ofSeconds(61)));

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.PROCESSED);

            var row = delivery(fixture, verification);
            assertThat(row.attempts()).isEqualTo(1);
            assertThat(row.claim()).isNull();
            assertThat(row.deliveredAt()).isEqualTo(fixture.clock.instant());
            assertThat(row.protectedCode()).isNull();
            assertThat(retries(fixture, verification)).isZero();
        }
    }

    @Test
    void reclaimedDeliveryIsLeftToTheNewClaim() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var store = fixture.bean(AccountVerificationStore.class);
            UUID laterClaim = UUID.randomUUID();
            var mailer = delivery(fixture, (recipient, subject, body) -> {
                fixture.clock.tick(Duration.ofSeconds(61));
                // Another execution takes the expired claim while this attempt is still sending.
                assertThat(store.claimDelivery(verification, fixture.clock.instant(), laterClaim)).isPresent();
                throw new IllegalStateException("Synthetic slow transport failure");
            });

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.DUPLICATE);

            var row = delivery(fixture, verification);
            assertThat(row.attempts()).isEqualTo(2);
            assertThat(row.claim()).isEqualTo(laterClaim);
            assertThat(row.deliveredAt()).isNull();
            assertThat(retries(fixture, verification)).isZero();
        }
    }

    @Test
    void failedSendAfterTheCredentialWasRevokedIsNotRetried() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var store = fixture.bean(AccountVerificationStore.class);
            var transactions = new TransactionTemplate(fixture.transactions());
            var mailer = delivery(fixture, (recipient, subject, body) -> {
                fixture.clock.tick(Duration.ofSeconds(5));
                transactions.executeWithoutResult(status ->
                        store.retire(scope(fixture, verification), fixture.clock.instant()));
                throw new IllegalStateException("Synthetic transport failure");
            });

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.STALE);

            assertThat(retries(fixture, verification)).isZero();
            assertThat(delivery(fixture, verification).protectedCode()).isNull();
        }
    }

    @Test
    void failedSendAfterTheCredentialExpiresIsStaleAndLeavesTheClaim() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var claimed = new AtomicReference<DeliveryRow>();
            var mailer = delivery(fixture, (recipient, subject, body) -> {
                claimed.set(delivery(fixture, verification));
                // Finish exactly at expiresAt to prove the settlement requires expiresAt > now.
                fixture.clock.tick(Duration.ofMinutes(10));
                throw new IllegalStateException("Synthetic stalled transport failure");
            });

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.STALE);

            assertThat(claimed.get().claim()).isNotNull();
            assertThat(claimed.get().protectedCode()).isNotNull();
            assertThat(delivery(fixture, verification)).isEqualTo(claimed.get());
            assertThat(retries(fixture, verification)).isZero();
        }
    }

    @Test
    void acceptedSendAfterTheCredentialExpiresIsStaleAndNotDelivered() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID verification = issue(fixture);
            var claimed = new AtomicReference<DeliveryRow>();
            var mailer = delivery(fixture, (recipient, subject, body) -> {
                claimed.set(delivery(fixture, verification));
                fixture.clock.tick(Duration.ofMinutes(11));
            });

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.STALE);

            assertThat(claimed.get().claim()).isNotNull();
            var row = delivery(fixture, verification);
            assertThat(row).isEqualTo(claimed.get());
            assertThat(row.deliveredAt()).isNull();
            assertThat(row.protectedCode()).isNotNull();
            assertThat(retries(fixture, verification)).isZero();
        }
    }

    private static UUID issue(SessionTestFixture fixture) {
        return fixture.bean(AccountLifecycleSecurity.class).requestEntry(EMAIL, Purpose.REGISTER, NONCE, IP, null)
                .first();
    }

    private static AccountVerificationDelivery delivery(SessionTestFixture fixture, MailDelivery smtp) {
        return new AccountVerificationDelivery(fixture.bean(AccountVerificationStore.class), fixture.crypto(),
                fixture.bean(AccountVerificationOutbox.class), smtp, fixture.clock, fixture.transactions(), LINKS);
    }

    private static DeliveryRow delivery(SessionTestFixture fixture, UUID verification) {
        return fixture.jdbc().queryForObject("""
                SELECT delivery_attempts, delivery_attempt_id, delivery_deadline, next_delivery_at,
                       delivered_at, protected_code FROM public.account_email_verification WHERE id = ?
                """, (row, index) -> new DeliveryRow(row.getInt("delivery_attempts"),
                row.getObject("delivery_attempt_id", UUID.class), instant(row, "delivery_deadline"),
                instant(row, "next_delivery_at"), instant(row, "delivered_at"), row.getString("protected_code")),
                verification);
    }

    private static int retries(SessionTestFixture fixture, UUID verification) {
        return fixture.jdbc().queryForObject("""
                SELECT count(*) FROM public.async_outbox WHERE event_or_task_id = ? AND dispatch_no = 2
                """, Integer.class, verification);
    }

    private static String scope(SessionTestFixture fixture, UUID verification) {
        return fixture.jdbc().queryForObject(
                "SELECT operation_scope FROM public.account_email_verification WHERE id = ?", String.class,
                verification);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private record DeliveryRow(int attempts, UUID claim, Instant lease, Instant nextDeliveryAt, Instant deliveredAt,
            String protectedCode) { }
}
