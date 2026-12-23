package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.verification.AccountEmailVerificationEntity.DeliveryOutcome;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;

import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class AccountVerificationRepository {
    public static final Duration DELIVERY_LEASE = Duration.ofSeconds(60);
    public static final Duration DELIVERY_RETRY_DELAY = Duration.ofSeconds(30);
    public static final int MAX_DELIVERY_ATTEMPTS = 3;

    private static final String ACTIVE = """
            entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
            """;
    private final EntityManager entities;
    private final TransactionTemplate transactions;

    public AccountVerificationRepository(EntityManager entities, PlatformTransactionManager transactionManager) {
        this.entities = entities;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * The per-request advisory lock is database-level serialization used by the idempotency
     * protocol; JPQL has no advisory-lock equivalent. Parameters are bound, not concatenated.
     */
    public void lockRequest(String scope, String operation, String digest) {
        entities.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 3056729))")) {
                statement.setString(1, scope + ":" + operation + ":" + digest);
                statement.execute();
            }
        });
    }

    public void retire(String scope, Instant now) {
        entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity SET entity.revokedAt = :now, entity.protectedCode = NULL
                WHERE entity.operationScope = :scope AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL
                """).setParameter("now", now).setParameter("scope", scope).executeUpdate();
    }

    public void revokeInvitation(UUID invitationId, Instant now) {
        entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity SET entity.revokedAt = :now, entity.protectedCode = NULL
                WHERE entity.invitationId = :invitationId
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL
                """).setParameter("now", now).setParameter("invitationId", invitationId).executeUpdate();
    }

    public void create(AccountEmailVerificationEntity verification) {
        entities.persist(verification);
    }

    public Optional<Pair> activeEmailChange(UUID account, long credentialVersion, String oldEmail, String newEmail,
            Instant now) {
        return entities.createQuery("""
                SELECT oldCode, newCode
                FROM AccountEmailVerificationEntity oldCode, AccountEmailVerificationEntity newCode
                WHERE newCode.pairId = oldCode.pairId
                  AND newCode.accountId = oldCode.accountId
                  AND newCode.purpose = oldCode.purpose
                  AND newCode.credentialVersion = oldCode.credentialVersion
                  AND oldCode.accountId = :account
                  AND oldCode.credentialVersion = :credentialVersion
                  AND oldCode.purpose = :purpose
                  AND oldCode.side = 'OLD' AND newCode.side = 'NEW'
                  AND oldCode.emailNormalized = :oldEmail AND newCode.emailNormalized = :newEmail
                  AND oldCode.consumedAt IS NULL AND newCode.consumedAt IS NULL
                  AND oldCode.revokedAt IS NULL AND newCode.revokedAt IS NULL
                  AND oldCode.expiresAt > :now AND newCode.expiresAt > :now
                  AND oldCode.failedAttempts < 5 AND newCode.failedAttempts < 5
                  AND (oldCode.deliveredAt IS NOT NULL OR oldCode.protectedCode IS NOT NULL
                    OR oldCode.deliveryOutcome = :unknown)
                  AND (newCode.deliveredAt IS NOT NULL OR newCode.protectedCode IS NOT NULL
                    OR newCode.deliveryOutcome = :unknown)
                ORDER BY oldCode.expiresAt DESC
                """, Object[].class)
                .setParameter("account", account)
                .setParameter("credentialVersion", credentialVersion)
                .setParameter("purpose", Purpose.EMAIL_CHANGE)
                .setParameter("oldEmail", oldEmail)
                .setParameter("newEmail", newEmail)
                .setParameter("now", now)
                .setParameter("unknown", DeliveryOutcome.UNKNOWN)
                .setMaxResults(1)
                .getResultList().stream()
                .findFirst()
                .map(row -> new Pair((AccountEmailVerificationEntity) row[0], (AccountEmailVerificationEntity) row[1]));
    }

    public Optional<AccountEmailVerificationEntity> activePasswordReset(String email, String entryDigest,
            Instant now) {
        return entities.createQuery("""
                SELECT entity FROM AccountEmailVerificationEntity entity
                WHERE entity.purpose = :purpose AND entity.emailNormalized = :email
                  AND entity.entryDigest = :entryDigest AND entity.consumedAt IS NULL
                  AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                ORDER BY entity.expiresAt DESC
                """, AccountEmailVerificationEntity.class)
                .setParameter("purpose", Purpose.PASSWORD_RESET)
                .setParameter("email", email)
                .setParameter("entryDigest", entryDigest)
                .setParameter("now", now)
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    public Optional<AccountEmailVerificationEntity> read(UUID id, Instant now) {
        return entities.createQuery("SELECT entity FROM AccountEmailVerificationEntity entity WHERE entity.id = :id AND "
                + ACTIVE, AccountEmailVerificationEntity.class)
                .setParameter("id", id).setParameter("now", now).getResultList().stream().findFirst();
    }

    public Optional<AccountEmailVerificationEntity> lock(UUID id, Instant now) {
        return entities.createQuery("SELECT entity FROM AccountEmailVerificationEntity entity WHERE entity.id = :id AND "
                + ACTIVE, AccountEmailVerificationEntity.class)
                .setParameter("id", id).setParameter("now", now)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst();
    }

    public Optional<AccountEmailVerificationEntity> current(String scope, Instant now) {
        return entities.createQuery("""
                SELECT entity FROM AccountEmailVerificationEntity entity
                WHERE entity.operationScope = :scope AND entity.consumedAt IS NULL
                  AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                """, AccountEmailVerificationEntity.class)
                .setParameter("scope", scope).setParameter("now", now).getResultList().stream().findFirst();
    }

    public Optional<AccountEmailVerificationEntity> invitation(String digest, Instant now) {
        return entities.createQuery("""
                SELECT entity FROM AccountEmailVerificationEntity entity
                WHERE entity.codeDigest = :digest AND entity.purpose IN :purposes
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                """, AccountEmailVerificationEntity.class)
                .setParameter("digest", digest)
                .setParameter("purposes", java.util.List.of(Purpose.INVITE_TEACHER, Purpose.INVITE_ADMIN))
                .setParameter("now", now)
                .getResultList().stream().findFirst();
    }

    /**
     * Reads a retained invitation token without requiring an unexpired credential. Expired tokens
     * remain addressable so the recipient can request a replacement for the same invitation.
     */
    public Optional<AccountEmailVerificationEntity> invitationIncludingExpired(String digest) {
        return entities.createQuery("""
                SELECT entity FROM AccountEmailVerificationEntity entity
                WHERE entity.codeDigest = :digest AND entity.purpose IN :purposes
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL
                ORDER BY entity.expiresAt DESC
                """, AccountEmailVerificationEntity.class)
                .setParameter("digest", digest)
                .setParameter("purposes", java.util.List.of(Purpose.INVITE_TEACHER, Purpose.INVITE_ADMIN))
                .setMaxResults(1)
                .getResultList().stream().findFirst();
    }

    public int incrementFailures(UUID id, Instant now) {
        return entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity
                SET entity.failedAttempts = entity.failedAttempts + 1,
                    entity.protectedCode = CASE WHEN entity.failedAttempts = 4 THEN NULL ELSE entity.protectedCode END
                WHERE entity.id = :id AND entity.failedAttempts < 5
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                """).setParameter("id", id).setParameter("now", now).executeUpdate();
    }

    public boolean consume(UUID id, String entryDigest, Instant now) {
        return entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity
                SET entity.consumedAt = :now, entity.protectedCode = NULL,
                    entity.entryDigest = COALESCE(entity.entryDigest, :entryDigest)
                WHERE entity.id = :id AND entity.failedAttempts < 5
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                """).setParameter("now", now).setParameter("entryDigest", entryDigest).setParameter("id", id)
                .executeUpdate() == 1;
    }

    public Optional<AccountSecurityRequestEntity> replay(String scope, String operation, String keyDigest,
            Instant now) {
        entities.createQuery("""
                DELETE FROM AccountSecurityRequestEntity request
                WHERE request.id.requestScope = :scope AND request.id.operation = :operation
                  AND request.id.keyDigest = :keyDigest AND request.expiresAt <= :now
                """).setParameter("scope", scope).setParameter("operation", operation)
                .setParameter("keyDigest", keyDigest).setParameter("now", now).executeUpdate();
        return Optional.ofNullable(entities.find(AccountSecurityRequestEntity.class,
                new AccountSecurityRequestKey(scope, operation, keyDigest)));
    }

    public void remember(String scope, String operation, String keyDigest, String fingerprint, UUID first,
            UUID second, Instant verificationExpiresAt, String error, Instant now) {
        entities.persist(new AccountSecurityRequestEntity(
                new AccountSecurityRequestKey(scope, operation, keyDigest), fingerprint, first, second,
                verificationExpiresAt, error, now.plusSeconds(86_400)));
    }

    public void audit(UUID accountId, String operation, Instant now) {
        entities.persist(new AccountSecurityAuditEntity(accountId, operation, now));
    }

    public Optional<AccountEmailVerificationEntity> claimDelivery(UUID id, Instant now, UUID attempt) {
        return transactions.execute(status -> {
            var entity = entities.find(AccountEmailVerificationEntity.class, id, LockModeType.PESSIMISTIC_WRITE);
            if (entity == null) {
                return Optional.empty();
            }
            if (entity.deliveryOutcome() == DeliveryOutcome.SENDING) {
                if (!entity.deliveryInFlight(now)) {
                    // The first worker could have submitted the message before losing its lease.
                    entity.abandonSubmission();
                }
                return Optional.empty();
            }
            if (!claimable(entity, now)) {
                return Optional.empty();
            }
            entity.claimDelivery(attempt, now.plus(DELIVERY_LEASE));
            return Optional.of(entity);
        });
    }

    private static boolean claimable(AccountEmailVerificationEntity entity, Instant now) {
        return entity.active(now) && entity.protectedCode() != null
                && entity.deliveryAttempts() < MAX_DELIVERY_ATTEMPTS
                && !entity.nextDeliveryAt().isAfter(now)
                && (entity.deliveryDeadline() == null || !entity.deliveryDeadline().isAfter(now));
    }

    public boolean deliveryInFlight(UUID id, Instant now) {
        var entity = entities.find(AccountEmailVerificationEntity.class, id);
        return entity != null && entity.deliveryInFlight(now);
    }

    public boolean mayDeliver(UUID id, UUID attempt, Instant now) {
        var entity = entities.find(AccountEmailVerificationEntity.class, id);
        return entity != null && entity.mayDeliver(attempt, now);
    }

    public boolean renewDelivery(UUID id, UUID attempt, Instant now) {
        return Boolean.TRUE.equals(transactions.execute(status -> entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity
                SET entity.deliveryDeadline = CASE WHEN entity.expiresAt < :deadline
                    THEN entity.expiresAt ELSE :deadline END
                WHERE entity.id = :id AND entity.deliveryAttemptId = :attempt
                  AND entity.deliveryDeadline > :now AND entity.protectedCode IS NOT NULL
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                """).setParameter("deadline", now.plus(DELIVERY_LEASE)).setParameter("now", now)
                .setParameter("id", id).setParameter("attempt", attempt).executeUpdate() == 1));
    }

    public boolean beginDelivery(UUID id, UUID attempt, Instant now) {
        return Boolean.TRUE.equals(transactions.execute(status -> entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity SET entity.deliveryOutcome = :sending
                WHERE entity.id = :id AND entity.deliveryAttemptId = :attempt
                  AND entity.deliveryDeadline > :now AND entity.protectedCode IS NOT NULL
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                  AND (entity.deliveryOutcome IS NULL OR entity.deliveryOutcome <> :sending)
                """).setParameter("sending", DeliveryOutcome.SENDING).setParameter("now", now)
                .setParameter("id", id).setParameter("attempt", attempt).executeUpdate() == 1));
    }

    /**
     * Settles the attempt that still owns the claim. The claim identifier, not the lease deadline,
     * decides the owner, including a response that arrives shortly after lease expiry. A takeover or
     * an expired or retired credential prevents settlement and scheduling a retry.
     */
    public boolean finishDelivery(UUID id, UUID attempt, DeliveryOutcome outcome, Instant retryAt, Instant now) {
        return entities.createQuery("""
                UPDATE AccountEmailVerificationEntity entity
                SET entity.deliveryOutcome = :outcome, entity.deliveredAt = :deliveredAt,
                    entity.protectedCode = CASE WHEN :retry = TRUE THEN entity.protectedCode ELSE NULL END,
                    entity.deliveryAttemptId = NULL, entity.deliveryDeadline = NULL,
                    entity.nextDeliveryAt = :nextDeliveryAt
                WHERE entity.id = :id AND entity.deliveryAttemptId = :attempt
                  AND entity.consumedAt IS NULL AND entity.revokedAt IS NULL AND entity.expiresAt > :now
                  AND entity.protectedCode IS NOT NULL
                """).setParameter("now", now)
                .setParameter("deliveredAt", outcome == DeliveryOutcome.ACCEPTED ? now : null)
                .setParameter("outcome", outcome).setParameter("retry", retryAt != null)
                .setParameter("nextDeliveryAt", retryAt == null ? now : retryAt)
                .setParameter("id", id)
                .setParameter("attempt", attempt)
                .executeUpdate() == 1;
    }

    public void cleanExpired(Instant now, Duration retention) {
        transactions.executeWithoutResult(status -> {
            entities.createQuery("""
                    UPDATE AccountEmailVerificationEntity entity SET entity.deliveryOutcome = :unknown,
                        entity.protectedCode = NULL, entity.deliveryAttemptId = NULL, entity.deliveryDeadline = NULL
                    WHERE entity.deliveryOutcome = :sending AND entity.deliveryDeadline <= :now
                    """).setParameter("sending", DeliveryOutcome.SENDING)
                    .setParameter("unknown", DeliveryOutcome.UNKNOWN).setParameter("now", now).executeUpdate();
            entities.createQuery("""
                    UPDATE AccountEmailVerificationEntity entity SET entity.protectedCode = NULL
                    WHERE entity.protectedCode IS NOT NULL
                      AND (entity.expiresAt <= :now
                        OR (entity.deliveryAttempts >= :limit AND entity.deliveryDeadline <= :now))
                    """).setParameter("now", now).setParameter("limit", MAX_DELIVERY_ATTEMPTS).executeUpdate();
            entities.createQuery("""
                    DELETE FROM AccountSecurityRequestEntity request WHERE request.expiresAt <= :now
                    """).setParameter("now", now).executeUpdate();
            entities.createQuery("""
                    DELETE FROM AccountEmailVerificationEntity entity WHERE entity.expiresAt <= :cutoff
                    """).setParameter("cutoff", now.minus(retention))
                    .executeUpdate();
        });
    }

    public record Pair(AccountEmailVerificationEntity oldCode, AccountEmailVerificationEntity newCode) { }
}
