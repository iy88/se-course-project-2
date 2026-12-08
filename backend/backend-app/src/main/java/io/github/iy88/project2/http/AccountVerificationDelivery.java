package io.github.iy88.project2.http;

import io.github.iy88.project2.core.async.DeliveryDisposition;
import io.github.iy88.project2.smtp.MailDelivery;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class AccountVerificationDelivery {
    private final AccountVerificationStore store;
    private final AccountVerificationCrypto crypto;
    private final AccountVerificationOutbox outbox;
    private final MailDelivery smtp;
    private final Clock clock;
    private final AccountInvitationLinks links;
    private final TransactionTemplate transactions;

    AccountVerificationDelivery(AccountVerificationStore store, AccountVerificationCrypto crypto,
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

    DeliveryDisposition deliver(UUID id) {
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
        transactions.executeWithoutResult(tx -> complete(item, attempt, sent, clock.instant()));
        return DeliveryDisposition.PROCESSED;
    }

    private boolean send(AccountVerificationStore.Delivery item) {
        try {
            String secret = crypto.unprotect(item.id(), item.protectedCode());
            switch (item.purpose()) {
                case INVITE_TEACHER, INVITE_ADMIN -> smtp.send(item.email(), "Activate your account",
                        "Open your invitation link to set your display name and password:\n"
                        + links.url(item.purpose(), secret));
                default -> smtp.send(item.email(), "Your verification code", "Verification code: " + secret);
            }
            return true;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(AccountVerificationDelivery.class).warn("Account verification delivery failed");
            return false;
        }
    }

    private void complete(AccountVerificationStore.Delivery item, UUID attempt, boolean sent, Instant finishedAt) {
        if (!store.finishDelivery(item.id(), attempt, sent, finishedAt)) {
            return;
        }
        Instant next = finishedAt.plusSeconds(30);
        if (!sent && item.attempts() < 3 && next.isBefore(item.expiresAt())) {
            outbox.record(item.id(), item.attempts() + 1, next);
        }
    }
}
