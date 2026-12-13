package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.smtp.MailDelivery;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public class AccountVerificationDelivery {
    private final AccountVerificationStore store;
    private final AccountVerificationCrypto crypto;
    private final AccountVerificationOutbox outbox;
    private final MailDelivery smtp;
    private final Clock clock;
    private final AccountInvitationLinks links;
    private final TransactionTemplate transactions;

    public AccountVerificationDelivery(AccountVerificationStore store, AccountVerificationCrypto crypto,
            AccountVerificationOutbox outbox, MailDelivery smtp, Clock clock, PlatformTransactionManager manager,
            AccountInvitationLinks links) {
        this.store = store;
        this.crypto = crypto;
        this.outbox = outbox;
        this.smtp = smtp;
        this.clock = clock;
        this.links = links;
        transactions = new TransactionTemplate(manager);
    }

    public DeliveryDisposition deliver(UUID id) {
        UUID attempt = UUID.randomUUID();
        var claimed = store.claimDelivery(id, clock.instant(), attempt);
        if (claimed.isEmpty()) {
            return store.deliveryInFlight(id, clock.instant())
                    ? DeliveryDisposition.DEFERRED : DeliveryDisposition.DUPLICATE;
        }
        var item = claimed.get();
        if (!store.mayDeliver(id, attempt, clock.instant())) {
            return DeliveryDisposition.STALE;
        }
        boolean sent = send(item);
        return transactions.execute(tx -> complete(item, attempt, sent, clock.instant()));
    }

    private boolean send(AccountVerificationStore.Delivery item) {
        try {
            String secret = crypto.unprotect(item.id(), item.protectedCode());
            var email = AccountVerificationEmail.render(item, secret, links);
            smtp.sendHtml(item.email(), email.subject(), email.html());
            return true;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AccountVerificationDelivery.class).warn("Account verification delivery failed");
            return false;
        }
    }

    private DeliveryDisposition complete(AccountVerificationStore.Delivery item, UUID attempt, boolean sent,
            Instant finishedAt) {
        // False means the lease expired, the claim was taken over or the credential stopped being
        // deliverable. A settle that still succeeds leaves only the first explanation.
        boolean leaseLive = store.mayDeliver(item.id(), attempt, finishedAt);
        if (!store.finishDelivery(item.id(), attempt, sent, finishedAt)) {
            return store.deliveryInFlight(item.id(), finishedAt)
                    ? DeliveryDisposition.DUPLICATE : DeliveryDisposition.STALE;
        }
        Instant next = finishedAt.plusSeconds(30);
        if (!sent && item.attempts() < 3 && next.isBefore(item.expiresAt())) {
            outbox.record(item.id(), item.attempts() + 1, next);
            if (!leaseLive) {
                // The retry reuses the same code; the address may already have received it.
                LoggerFactory.getLogger(AccountVerificationDelivery.class).warn(
                        "Account verification delivery {} outlived its lease with an unknown SMTP outcome; "
                                + "delivery {} is scheduled", item.id(), item.attempts() + 1);
            }
        }
        return DeliveryDisposition.PROCESSED;
    }
}
