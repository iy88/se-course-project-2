package io.github.iy88.project2.account.profile;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AccountAvatarCleanupRepository {
    private final EntityManager entities;

    public AccountAvatarCleanupRepository(EntityManager entities) {
        this.entities = entities;
    }

    /**
     * Enqueues an object for deletion exactly once per key. PostgreSQL upsert is retained because a
     * JPQL read-then-persist race would abort the surrounding transaction on the unique key.
     */
    @Transactional
    public void enqueue(String objectKey, Instant availableAt) {
        entities.createNativeQuery("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at)
                VALUES (:id, :objectKey, :availableAt)
                ON CONFLICT (object_key) DO NOTHING
                """)
                .setParameter("id", java.util.UUID.randomUUID())
                .setParameter("objectKey", objectKey)
                .setParameter("availableAt", availableAt)
                .executeUpdate();
    }

    @Transactional
    public void deleteByObjectKey(String objectKey) {
        entities.createQuery("""
                DELETE FROM AccountAvatarCleanupEntity cleanup WHERE cleanup.objectKey = :objectKey
                """).setParameter("objectKey", objectKey).executeUpdate();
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
