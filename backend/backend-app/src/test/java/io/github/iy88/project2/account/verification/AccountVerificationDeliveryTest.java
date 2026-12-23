package io.github.iy88.project2.account.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.testsupport.LoopbackSmtpServer;
import io.github.iy88.project2.account.testsupport.LoopbackSmtpServer.FinalReply;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountEmailVerificationEntity.DeliveryOutcome;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.MailDelivery.Result;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class AccountVerificationDeliveryTest {
    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    private static final String RECIPIENT = "recipient@example.test";
    private static final AccountInvitationLinks LINKS = AccountInvitationLinks.configured(
            "https://learn.example.test", "https://admin.example.test");
    private final AccountVerificationStore store = mock(AccountVerificationStore.class);
    private final AccountVerificationCrypto crypto = mock(AccountVerificationCrypto.class);
    private final AccountVerificationOutbox outbox = mock(AccountVerificationOutbox.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);

    @BeforeEach
    void ownTheClaim() {
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(store.mayDeliver(eq(ID), any(), eq(NOW))).thenReturn(true);
        when(store.beginDelivery(eq(ID), any(), eq(NOW))).thenReturn(true);
        when(crypto.unprotect(ID, "protected-code-fixture")).thenReturn("123456");
    }

    @ParameterizedTest
    @CsvSource({
        "DISCONNECT, UNKNOWN, false",
        "TEMPORARY_REJECTION, REJECTED, true",
        "PERMANENT_REJECTION, REJECTED, false"
    })
    void classifiesFinalSmtpReplyOverALoopbackSocket(FinalReply reply, DeliveryOutcome outcome, boolean retry)
            throws Exception {
        claim(1, 600);
        Instant retryAt = retry ? NOW.plusSeconds(30) : null;
        when(store.finishDelivery(eq(ID), any(), eq(outcome), eq(retryAt), eq(NOW))).thenReturn(true);
        try (var smtp = new LoopbackSmtpServer(RECIPIENT, reply)) {
            assertThat(delivery(smtp.delivery(), Duration.ofSeconds(15)).deliver(ID))
                    .isEqualTo(DeliveryDisposition.PROCESSED);
            assertThat(smtp.receivedMessage()).contains("Content-Type: text/html");
        }

        verify(store).beginDelivery(eq(ID), any(), eq(NOW));
        verify(store).finishDelivery(eq(ID), any(), eq(outcome), eq(retryAt), eq(NOW));
        if (retry) {
            verify(outbox).record(ID, 2, retryAt);
        } else {
            verifyNoInteractions(outbox);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "NOT_SENT, NOT_SENT, 1, 600, true",
        "NOT_SENT, NOT_SENT, 3, 600, false",
        "NOT_SENT, NOT_SENT, 1, 30, false",
        "TEMPORARY_REJECTION, REJECTED, 1, 600, true",
        "REJECTED, REJECTED, 1, 600, false",
        "UNKNOWN, UNKNOWN, 1, 600, false",
        "ACCEPTED, ACCEPTED, 1, 600, false"
    })
    void schedulesOnlyDefinitelyUnsubmittedOrTemporarilyRejectedMail(Result result, DeliveryOutcome outcome,
            int attemptNumber, long ttlSeconds, boolean retry) {
        claim(attemptNumber, ttlSeconds);
        Instant retryAt = retry ? NOW.plusSeconds(30) : null;
        when(store.finishDelivery(eq(ID), any(), eq(outcome), eq(retryAt), eq(NOW))).thenReturn(true);
        var delivery = delivery((recipient, subject, html, beginSubmission) -> {
            assertThat(html).contains("123456");
            if (result != Result.NOT_SENT) {
                assertThat(beginSubmission.getAsBoolean()).isTrue();
            }
            return result;
        }, Duration.ofSeconds(15));

        assertThat(delivery.deliver(ID)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(store).finishDelivery(eq(ID), any(), eq(outcome), eq(retryAt), eq(NOW));
        if (retry) {
            verify(outbox).record(ID, attemptNumber + 1, retryAt);
        } else {
            verifyNoInteractions(outbox);
        }
    }

    @Test
    void slowSmtpRenewsTheSameClaimAndUnconfirmedSubmissionIsTerminal() {
        claim(1, 600);
        var renewed = new CountDownLatch(2);
        when(store.renewDelivery(eq(ID), any(), eq(NOW))).thenAnswer(call -> {
            renewed.countDown();
            return true;
        });
        when(store.finishDelivery(eq(ID), any(), eq(DeliveryOutcome.UNKNOWN), isNull(), eq(NOW))).thenReturn(true);
        var delivery = delivery((recipient, subject, html, beginSubmission) -> {
            assertThat(beginSubmission.getAsBoolean()).isTrue();
            awaitRenewals(renewed);
            throw new IllegalStateException("Synthetic lost final SMTP response");
        }, Duration.ofMillis(5));

        assertThat(delivery.deliver(ID)).isEqualTo(DeliveryDisposition.PROCESSED);
        var claim = ArgumentCaptor.forClass(UUID.class);
        verify(store).claimDelivery(eq(ID), eq(NOW), claim.capture());
        verify(store, atLeast(2)).renewDelivery(ID, claim.getValue(), NOW);
        verify(store).finishDelivery(ID, claim.getValue(), DeliveryOutcome.UNKNOWN, null, NOW);
        verifyNoInteractions(outbox);
    }

    private void claim(int attempts, long ttlSeconds) {
        when(store.claimDelivery(eq(ID), eq(NOW), any())).thenReturn(Optional.of(
                new AccountVerificationStore.Delivery(ID, RECIPIENT, Purpose.REGISTER, null,
                        "protected-code-fixture", attempts, NOW.plusSeconds(ttlSeconds))));
    }

    private AccountVerificationDelivery delivery(MailDelivery smtp, Duration interval) {
        return new AccountVerificationDelivery(store, crypto, outbox, smtp, Clock.fixed(NOW, ZoneOffset.UTC),
                manager, LINKS, interval);
    }

    private static void awaitRenewals(CountDownLatch renewed) {
        try {
            assertThat(renewed.await(2, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted waiting for mail lease renewal", interrupted);
        }
    }
}
