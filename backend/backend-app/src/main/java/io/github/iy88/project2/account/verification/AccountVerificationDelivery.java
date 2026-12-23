package io.github.iy88.project2.account.verification;

import static io.github.iy88.project2.account.verification.AccountVerificationRepository.DELIVERY_LEASE;
import static io.github.iy88.project2.account.verification.AccountVerificationRepository.DELIVERY_RETRY_DELAY;
import static io.github.iy88.project2.account.verification.AccountVerificationRepository.MAX_DELIVERY_ATTEMPTS;

import io.github.iy88.project2.account.verification.AccountEmailVerificationEntity.DeliveryOutcome;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import io.github.iy88.project2.smtp.MailDelivery;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public class AccountVerificationDelivery {
    private static final Logger LOG = LoggerFactory.getLogger(AccountVerificationDelivery.class);
    private final AccountVerificationStore store;
    private final AccountVerificationCrypto crypto;
    private final AccountVerificationOutbox outbox;
    private final MailDelivery smtp;
    private final Clock clock;
    private final AccountInvitationLinks links;
    private final TransactionTemplate transactions;
    private final Duration heartbeatInterval;

    public AccountVerificationDelivery(AccountVerificationStore store, AccountVerificationCrypto crypto,
            AccountVerificationOutbox outbox, MailDelivery smtp, Clock clock, PlatformTransactionManager manager,
            AccountInvitationLinks links) {
        this(store, crypto, outbox, smtp, clock, manager, links, WorkLease.interval(DELIVERY_LEASE));
    }

    AccountVerificationDelivery(AccountVerificationStore store, AccountVerificationCrypto crypto,
            AccountVerificationOutbox outbox, MailDelivery smtp, Clock clock, PlatformTransactionManager manager,
            AccountInvitationLinks links, Duration heartbeatInterval) {
        this.store = store;
        this.crypto = crypto;
        this.outbox = outbox;
        this.smtp = smtp;
        this.clock = clock;
        this.links = links;
        this.heartbeatInterval = heartbeatInterval;
        transactions = new TransactionTemplate(manager);
    }

    public DeliveryDisposition deliver(UUID id) {
        UUID attempt = UUID.randomUUID();
        var claimed = store.claimDelivery(id, clock.instant(), attempt);
        if (claimed.isEmpty()) {
            return store.deliveryInFlight(id, clock.instant())
                    ? DeliveryDisposition.DEFERRED : DeliveryDisposition.DUPLICATE;
        }
        if (!store.mayDeliver(id, attempt, clock.instant())) {
            return DeliveryDisposition.STALE;
        }
        var item = claimed.orElseThrow();
        try (var lease = WorkLease.start(heartbeatInterval, () -> store.renewDelivery(id, attempt, clock.instant()))) {
            var result = send(item, new Submission(id, attempt, lease));
            return transactions.execute(tx -> complete(item, attempt, result, clock.instant()));
        }
    }

    private MailDelivery.Result send(AccountVerificationStore.Delivery item, Submission submission) {
        try {
            String secret = crypto.unprotect(item.id(), item.protectedCode());
            var email = AccountVerificationEmail.render(item, secret, links);
            return smtp.sendHtml(item.email(), email.subject(), email.html(), submission);
        } catch (RuntimeException failure) {
            return submission.started ? MailDelivery.Result.UNKNOWN : MailDelivery.Result.NOT_SENT;
        }
    }

    private DeliveryDisposition complete(AccountVerificationStore.Delivery item, UUID attempt,
            MailDelivery.Result result, Instant finishedAt) {
        var outcome = switch (result) {
            case NOT_SENT -> DeliveryOutcome.NOT_SENT;
            case TEMPORARY_REJECTION, REJECTED -> DeliveryOutcome.REJECTED;
            case UNKNOWN -> DeliveryOutcome.UNKNOWN;
            case ACCEPTED -> DeliveryOutcome.ACCEPTED;
        };
        var retryAt = retryAt(item, result, finishedAt);
        if (!store.finishDelivery(item.id(), attempt, outcome, retryAt, finishedAt)) {
            return store.deliveryInFlight(item.id(), finishedAt)
                    ? DeliveryDisposition.DUPLICATE : DeliveryDisposition.STALE;
        }
        if (retryAt != null) {
            outbox.record(item.id(), item.attempts() + 1, retryAt);
        }
        if (outcome != DeliveryOutcome.ACCEPTED) {
            LOG.warn("Account verification {} mail attempt {} ended with {}", item.id(), item.attempts(), result);
        }
        return DeliveryDisposition.PROCESSED;
    }

    private static Instant retryAt(AccountVerificationStore.Delivery item, MailDelivery.Result result, Instant now) {
        boolean retryable = result == MailDelivery.Result.NOT_SENT || result == MailDelivery.Result.TEMPORARY_REJECTION;
        Instant next = now.plus(DELIVERY_RETRY_DELAY);
        return retryable && item.attempts() < MAX_DELIVERY_ATTEMPTS && next.isBefore(item.expiresAt()) ? next : null;
    }

    private final class Submission implements BooleanSupplier {
        private final UUID id;
        private final UUID attempt;
        private final WorkLease lease;
        private boolean started;

        private Submission(UUID id, UUID attempt, WorkLease lease) {
            this.id = id;
            this.attempt = attempt;
            this.lease = lease;
        }

        @Override
        public boolean getAsBoolean() {
            lease.check();
            if (!store.beginDelivery(id, attempt, clock.instant())) {
                return false;
            }
            lease.check();
            started = true;
            return true;
        }
    }
}
