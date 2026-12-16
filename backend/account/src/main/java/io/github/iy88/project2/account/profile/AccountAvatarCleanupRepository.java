package io.github.iy88.project2.account.profile;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class AccountAvatarCleanupRepository {
    private final EntityManager entities;
    private final TransactionTemplate independent;

    public AccountAvatarCleanupRepository(EntityManager entities, PlatformTransactionManager transactions) {
        this.entities = entities;
        independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Enqueues an object for deletion exactly once per key and pulls an existing record earlier when
     * needed. PostgreSQL upsert is retained because a JPQL read-then-persist race would abort the
     * surrounding transaction on the unique key.
     */
    @Transactional
    public AccountAvatarCleanupEntity enqueue(String objectKey, Instant availableAt) {
        entities.createNativeQuery("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at)
                VALUES (:id, :objectKey, :availableAt)
                ON CONFLICT (object_key) DO NOTHING
                """)
                .setParameter("id", UUID.randomUUID())
                .setParameter("objectKey", objectKey)
                .setParameter("availableAt", availableAt)
                .executeUpdate();
        var cleanup = entities.createQuery("""
                SELECT cleanup FROM AccountAvatarCleanupEntity cleanup
                WHERE cleanup.objectKey = :objectKey
                """, AccountAvatarCleanupEntity.class)
                .setParameter("objectKey", objectKey)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Avatar cleanup row was not persisted"));
        cleanup.pullForward(availableAt);
        return cleanup;
    }

    /** Keeps the compensation visible even when the caller's transaction later rolls back. */
    public void enqueueIndependently(String objectKey, Instant availableAt) {
        independent.executeWithoutResult(status -> enqueue(objectKey, availableAt));
    }

    @Transactional
    public void deleteByObjectKey(String objectKey) {
        entities.createQuery("""
                DELETE FROM AccountAvatarCleanupEntity cleanup WHERE cleanup.objectKey = :objectKey
                """).setParameter("objectKey", objectKey).executeUpdate();
    }

    @Transactional
    public Optional<AccountAvatarCleanupEntity> lock(UUID id) {
        return Optional.ofNullable(entities.find(AccountAvatarCleanupEntity.class, id, LockModeType.PESSIMISTIC_WRITE));
    }

    @Transactional
    public Optional<AccountAvatarCleanupEntity> nextDue(Instant now) {
        return entities.createQuery("""
                SELECT cleanup FROM AccountAvatarCleanupEntity cleanup
                WHERE cleanup.availableAt <= :now
                ORDER BY cleanup.availableAt, cleanup.id
                """, AccountAvatarCleanupEntity.class)
                .setParameter("now", now)
                .setMaxResults(1)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst();
    }

    public void remove(AccountAvatarCleanupEntity cleanup) {
        entities.remove(cleanup);
    }
}
