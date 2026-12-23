package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountEmailVerificationEntity.DeliveryOutcome;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class AccountVerificationStore {
    private final AccountVerificationRepository records;

    public AccountVerificationStore(AccountVerificationRepository records) {
        this.records = records;
    }

    public void lockRequest(String scope, String operation, String digest) {
        records.lockRequest(scope, operation, digest);
    }

    public void retire(String scope, Instant now) {
        records.retire(scope, now);
    }

    public void revokeInvitation(UUID invitationId, Instant now) {
        records.revokeInvitation(invitationId, now);
    }

    public void create(Code issue, String protectedCode, Instant now) {
        records.create(new AccountEmailVerificationEntity(issue.id(), issue.email(), issue.purpose(), issue.scope(),
                issue.invitationId(), issue.accountId(), issue.credentialVersion(), issue.pair(), issue.side(),
                issue.entryDigest(), issue.digest(), protectedCode, issue.expiresAt(), now));
    }

    public Optional<Outcome> activeEmailChange(UUID account, long credentialVersion, String oldEmail,
            String newEmail, Instant now) {
        return records.activeEmailChange(account, credentialVersion, oldEmail, newEmail, now)
                .map(pair -> new Outcome(pair.oldCode().id(), pair.newCode().id(), pair.oldCode().expiresAt(), null));
    }

    public Optional<Code> activePasswordReset(String email, String entryDigest, Instant now) {
        return records.activePasswordReset(email, entryDigest, now).map(AccountVerificationStore::code);
    }

    public Optional<Code> read(UUID id, Instant now) {
        return records.read(id, now).map(AccountVerificationStore::code);
    }

    public Optional<Code> lock(UUID id, Instant now) {
        return records.lock(id, now).map(AccountVerificationStore::code);
    }

    public Optional<Code> current(String scope, Instant now) {
        return records.current(scope, now).map(AccountVerificationStore::code);
    }

    public Optional<Code> invitation(String digest, Instant now) {
        return records.invitation(digest, now).map(AccountVerificationStore::code);
    }

    /**
     * Reads a retained invitation token without requiring an unexpired credential. Expired tokens
     * remain addressable so the recipient can request a replacement for the same invitation.
     */
    public Optional<Code> invitationIncludingExpired(String digest) {
        return records.invitationIncludingExpired(digest).map(AccountVerificationStore::code);
    }

    public void incrementFailures(UUID id, Instant now) {
        records.incrementFailures(id, now);
    }

    public void consume(UUID id, String entryDigest, Instant now) {
        if (!records.consume(id, entryDigest, now)) {
            throw AccountSecurityFailures.result(AccountSecurityFailures.BAD_CODE);
        }
    }

    public Optional<Outcome> replay(String scope, String operation, String key, String fingerprint, Instant now) {
        return records.replay(scope, operation, key, now).map(request -> {
            if (!EntryTokenCodec.same(request.inputDigest(), fingerprint)) {
                throw AccountSecurityFailures.result("IDEMPOTENCY_CONFLICT");
            }
            return new Outcome(request.firstId(), request.secondId(), request.verificationExpiresAt(),
                    request.errorCode());
        });
    }

    public void remember(String scope, String operation, String key, String fingerprint, Outcome result, Instant now) {
        records.remember(scope, operation, key, fingerprint, result.first(), result.second(), result.expiresAt(),
                result.error(), now);
    }

    public void audit(UUID id, String operation, Instant now) {
        records.audit(id, operation, now);
    }

    public Optional<Delivery> claimDelivery(UUID id, Instant now, UUID attempt) {
        return records.claimDelivery(id, now, attempt)
                .map(item -> new Delivery(item.id(), item.emailNormalized(), item.purpose(), item.side(),
                        item.protectedCode(), item.deliveryAttempts(), item.expiresAt()));
    }

    public boolean deliveryInFlight(UUID id, Instant now) {
        return records.deliveryInFlight(id, now);
    }

    public boolean mayDeliver(UUID id, UUID attempt, Instant now) {
        return records.mayDeliver(id, attempt, now);
    }

    public boolean renewDelivery(UUID id, UUID attempt, Instant now) {
        return records.renewDelivery(id, attempt, now);
    }

    public boolean beginDelivery(UUID id, UUID attempt, Instant now) {
        return records.beginDelivery(id, attempt, now);
    }

    public boolean finishDelivery(UUID id, UUID attempt, DeliveryOutcome outcome, Instant retryAt, Instant now) {
        return records.finishDelivery(id, attempt, outcome, retryAt, now);
    }

    public void cleanExpired(Instant now, Duration retention) {
        records.cleanExpired(now, retention);
    }

    private static Code code(AccountEmailVerificationEntity entity) {
        return new Code(entity.id(), entity.emailNormalized(), entity.purpose(), entity.operationScope(),
                entity.invitationId(), entity.accountId(), entity.credentialVersion(), entity.pairId(), entity.side(),
                entity.entryDigest(), entity.codeDigest(), entity.expiresAt(), entity.failedAttempts());
    }

    public record Code(UUID id, String email, Purpose purpose, String scope, UUID invitationId, UUID accountId,
            Long credentialVersion, UUID pair, String side, String entryDigest, String digest, Instant expiresAt,
            int failedAttempts) { }

    public record Outcome(UUID first, UUID second, Instant expiresAt, String error, Long retryAfter) {
        public Outcome(UUID first, UUID second, Instant expiresAt, String error) {
            this(first, second, expiresAt, error, null);
        }

        public Outcome withRetryAfter(long seconds) {
            return new Outcome(first, second, expiresAt, error, seconds);
        }

        public static Outcome success() {
            return new Outcome(null, null, null, null);
        }

        public static Outcome failure(String code) {
            return new Outcome(null, null, null, code);
        }
    }

    public record Delivery(UUID id, String email, Purpose purpose, String side, String protectedCode,
            int attempts, Instant expiresAt) { }
}
