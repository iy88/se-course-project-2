package io.github.iy88.project2.account.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.LoopbackSmtpServer;
import io.github.iy88.project2.account.testsupport.LoopbackSmtpServer.FinalReply;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountInvitationLinks;
import io.github.iy88.project2.account.verification.AccountVerificationDelivery;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.MailDelivery.Result;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountDeliveryLeaseIT {
    private static final String EMAIL = "delivery-lease@example.test";
    private static final String NONCE = "delivery-lease-entry";
    private static final String IP = "127.0.0.10";
    private static final AccountInvitationLinks LINKS = AccountInvitationLinks.configured(
            "https://learn.example.test", "https://admin.example.test");

    @ParameterizedTest
    @CsvSource({
        "DISCONNECT, UNKNOWN, false",
        "TEMPORARY_REJECTION, REJECTED, true",
        "PERMANENT_REJECTION, REJECTED, false"
    })
    void persistsRealSmtpOutcomeAndDoesNotResubmitTerminalDeliveries(FinalReply reply, String outcome, boolean retry)
            throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle();
                var smtp = new LoopbackSmtpServer(EMAIL, reply)) {
            UUID verification = issue(fixture, EMAIL, NONCE);
            var mailer = delivery(fixture, smtp.delivery());

            assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(smtp.receivedMessage()).contains("Content-Type: text/html");
            var settled = delivery(fixture, verification);
            assertThat(settled.deliveryOutcome()).isEqualTo(outcome);
            assertThat(settled.attempts()).isEqualTo(1);
            assertThat(settled.claim()).isNull();
            assertThat(settled.lease()).isNull();
            assertThat(settled.deliveredAt()).isNull();
            if (retry) {
                assertThat(settled.protectedCode()).isNotNull();
                assertThat(settled.nextDeliveryAt()).isEqualTo(fixture.clock.instant().plusSeconds(30));
                assertThat(retries(fixture, verification)).isEqualTo(1);
            } else {
                assertThat(settled.protectedCode()).isNull();
                fixture.clock.tick(Duration.ofSeconds(61));
                assertThat(mailer.deliver(verification)).isEqualTo(DeliveryDisposition.DUPLICATE);
                assertThat(delivery(fixture, verification)).isEqualTo(settled);
                assertThat(retries(fixture, verification)).isZero();
            }
        }
    }

    @Test
    void failedSendRetriesTheSameRoundAfterLeaseBoundaries() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            UUID first = issue(fixture, "lease-59@example.test", "lease-59");
            var firstBodies = new ArrayList<String>();
            var failedBeforeLease = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                firstBodies.add(body);
                fixture.clock.tick(Duration.ofSeconds(59));
                return Result.NOT_SENT;
            });

            assertThat(failedBeforeLease.deliver(first)).isEqualTo(DeliveryDisposition.PROCESSED);
            var firstRow = delivery(fixture, first);
            assertThat(firstRow.attempts()).isEqualTo(1);
            assertThat(firstRow.claim()).isNull();
            assertThat(firstRow.lease()).isNull();
            assertThat(firstRow.deliveredAt()).isNull();
            assertThat(firstRow.protectedCode()).isNotNull();
            assertThat(firstRow.nextDeliveryAt()).isEqualTo(fixture.clock.instant().plusSeconds(30));
            assertThat(retries(fixture, first)).isEqualTo(1);

            fixture.clock.tick(Duration.ofSeconds(31));
            var retried = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                assertThat(beginSubmission.getAsBoolean()).isTrue();
                firstBodies.add(body);
                return Result.ACCEPTED;
            });
            assertThat(retried.deliver(first)).isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(firstBodies).hasSize(2).containsOnly(firstBodies.getFirst());
            var delivered = delivery(fixture, first);
            assertThat(delivered.attempts()).isEqualTo(2);
            assertThat(delivered.deliveredAt()).isEqualTo(fixture.clock.instant());
            assertThat(delivered.protectedCode()).isNull();

            UUID second = issue(fixture, "lease-61@example.test", "lease-61");
            var failedAfterLease = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                assertThat(beginSubmission.getAsBoolean()).isTrue();
                fixture.clock.tick(Duration.ofSeconds(61));
                return Result.TEMPORARY_REJECTION;
            });
            assertThat(failedAfterLease.deliver(second)).isEqualTo(DeliveryDisposition.PROCESSED);
            var expiredRow = delivery(fixture, second);
            assertThat(expiredRow.attempts()).isEqualTo(1);
            assertThat(expiredRow.claim()).isNull();
            assertThat(expiredRow.protectedCode()).isNotNull();
            assertThat(retries(fixture, second)).isEqualTo(1);
        }
    }

    @Test
    void staleAttemptsRespectNewerClaimsRevocationExpiryAndConcurrentClaims() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            var store = fixture.bean(AccountVerificationStore.class);
            var transactions = new TransactionTemplate(fixture.transactions());

            UUID accepted = issue(fixture, "lease-accepted@example.test", "lease-accepted");
            var acceptedMailer = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                assertThat(beginSubmission.getAsBoolean()).isTrue();
                fixture.clock.tick(Duration.ofSeconds(61));
                return Result.ACCEPTED;
            });
            assertThat(acceptedMailer.deliver(accepted)).isEqualTo(DeliveryDisposition.PROCESSED);
            var acceptedRow = delivery(fixture, accepted);
            assertThat(acceptedRow.attempts()).isEqualTo(1);
            assertThat(acceptedRow.claim()).isNull();
            assertThat(acceptedRow.deliveredAt()).isEqualTo(fixture.clock.instant());
            assertThat(acceptedRow.protectedCode()).isNull();
            assertThat(retries(fixture, accepted)).isZero();

            UUID reclaimed = issue(fixture, "lease-reclaimed@example.test", "lease-reclaimed");
            UUID laterClaim = UUID.randomUUID();
            var reclaimedMailer = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                fixture.clock.tick(Duration.ofSeconds(61));
                assertThat(store.claimDelivery(reclaimed, fixture.clock.instant(), laterClaim)).isPresent();
                assertThat(beginSubmission.getAsBoolean()).isFalse();
                return Result.NOT_SENT;
            });
            assertThat(reclaimedMailer.deliver(reclaimed)).isEqualTo(DeliveryDisposition.DUPLICATE);
            var reclaimedRow = delivery(fixture, reclaimed);
            assertThat(reclaimedRow.attempts()).isEqualTo(2);
            assertThat(reclaimedRow.claim()).isEqualTo(laterClaim);
            assertThat(reclaimedRow.deliveredAt()).isNull();
            assertThat(retries(fixture, reclaimed)).isZero();

            UUID revoked = issue(fixture, "lease-revoked@example.test", "lease-revoked");
            var revokedMailer = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                fixture.clock.tick(Duration.ofSeconds(5));
                transactions.executeWithoutResult(status ->
                        store.retire(scope(fixture, revoked), fixture.clock.instant()));
                assertThat(beginSubmission.getAsBoolean()).isFalse();
                return Result.NOT_SENT;
            });
            assertThat(revokedMailer.deliver(revoked)).isEqualTo(DeliveryDisposition.STALE);
            assertThat(retries(fixture, revoked)).isZero();
            assertThat(delivery(fixture, revoked).protectedCode()).isNull();

            UUID expiring = issue(fixture, "lease-expiring@example.test", "lease-expiring");
            var claimedBeforeExpiry = new AtomicReference<DeliveryRow>();
            var expiringMailer = delivery(fixture, (recipient, subject, body, beginSubmission) -> {
                assertThat(beginSubmission.getAsBoolean()).isTrue();
                claimedBeforeExpiry.set(delivery(fixture, expiring));
                fixture.clock.tick(Duration.ofMinutes(11));
                return Result.ACCEPTED;
            });
            assertThat(expiringMailer.deliver(expiring)).isEqualTo(DeliveryDisposition.STALE);
            assertThat(claimedBeforeExpiry.get().claim()).isNotNull();
            var expiringRow = delivery(fixture, expiring);
            assertThat(expiringRow).isEqualTo(claimedBeforeExpiry.get());
            assertThat(expiringRow.deliveredAt()).isNull();
            assertThat(expiringRow.protectedCode()).isNotNull();
            assertThat(retries(fixture, expiring)).isZero();

            UUID concurrent = issue(fixture, "lease-concurrent@example.test", "lease-concurrent");
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    return store.claimDelivery(concurrent, fixture.clock.instant(), UUID.randomUUID());
                });
                var second = pool.submit(() -> {
                    start.await();
                    return store.claimDelivery(concurrent, fixture.clock.instant(), UUID.randomUUID());
                });
                start.countDown();
                var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
                assertThat(results).filteredOn(java.util.Optional::isPresent).hasSize(1);
                assertThat(results).filteredOn(java.util.Optional::isEmpty).hasSize(1);
            }
            assertThat(store.deliveryInFlight(concurrent, fixture.clock.instant())).isTrue();
        }
    }

    @Test
    void renewalsProtectTheAttemptAndAbandonedSubmissionDoesNotGetReclaimed() throws Exception {
        try (var fixture = SessionTestFixture.accountLifecycle()) {
            var store = fixture.bean(AccountVerificationStore.class);
            UUID verification = issue(fixture, "lease-unknown@example.test", "lease-unknown");
            UUID attempt = UUID.randomUUID();
            assertThat(store.claimDelivery(verification, fixture.clock.instant(), attempt)).isPresent();
            assertThat(store.beginDelivery(verification, attempt, fixture.clock.instant())).isTrue();

            fixture.clock.tick(Duration.ofSeconds(45));
            assertThat(store.renewDelivery(verification, UUID.randomUUID(), fixture.clock.instant())).isFalse();
            assertThat(store.renewDelivery(verification, attempt, fixture.clock.instant())).isTrue();
            assertThat(delivery(fixture, verification).lease()).isEqualTo(fixture.clock.instant().plusSeconds(60));
            fixture.clock.tick(Duration.ofSeconds(20));
            assertThat(store.claimDelivery(verification, fixture.clock.instant(), UUID.randomUUID())).isEmpty();
            assertThat(store.deliveryInFlight(verification, fixture.clock.instant())).isTrue();

            fixture.clock.tick(Duration.ofSeconds(41));
            assertThat(store.renewDelivery(verification, attempt, fixture.clock.instant())).isFalse();
            assertThat(store.claimDelivery(verification, fixture.clock.instant(), UUID.randomUUID())).isEmpty();
            var row = delivery(fixture, verification);
            assertThat(row.deliveryOutcome()).isEqualTo("UNKNOWN");
            assertThat(row.attempts()).isEqualTo(1);
            assertThat(row.protectedCode()).isNull();
            assertThat(row.claim()).isNull();
            assertThat(retries(fixture, verification)).isZero();
        }
    }

    private static UUID issue(SessionTestFixture fixture, String email, String nonce) {
        return fixture.bean(AccountLifecycleSecurity.class).requestEntry(email, Purpose.REGISTER, nonce, IP, null)
                .first();
    }

    private static AccountVerificationDelivery delivery(SessionTestFixture fixture, MailDelivery smtp) {
        return new AccountVerificationDelivery(fixture.bean(AccountVerificationStore.class), fixture.crypto(),
                fixture.bean(AccountVerificationOutbox.class), smtp, fixture.clock, fixture.transactions(), LINKS);
    }

    private static DeliveryRow delivery(SessionTestFixture fixture, UUID verification) {
        return fixture.jdbc().queryForObject("""
                SELECT delivery_attempts, delivery_attempt_id, delivery_deadline, next_delivery_at,
                       delivered_at, protected_code, delivery_outcome
                FROM public.account_email_verification WHERE id = ?
                """, (row, index) -> new DeliveryRow(row.getInt("delivery_attempts"),
                row.getObject("delivery_attempt_id", UUID.class), instant(row, "delivery_deadline"),
                instant(row, "next_delivery_at"), instant(row, "delivered_at"), row.getString("protected_code"),
                row.getString("delivery_outcome")), verification);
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
            String protectedCode, String deliveryOutcome) { }
}
