package io.github.iy88.project2.account.session;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Optional;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;

@Repository
public class SessionGuardStore {
    private final EntityManager entities;

    public SessionGuardStore(EntityManagerFactory factory) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
    }

    public void insert(SessionGuardEntity guard) {
        entities.persist(guard);
    }

    public Optional<SessionGuardEntity> findActive(String digest) {
        return entities.createQuery("""
                select g from SessionGuardEntity g where g.tokenDigest = :digest and not exists (
                    select r.sessionId from SessionRevocationEntity r where r.sessionId = g.sessionId
                )
                """, SessionGuardEntity.class).setParameter("digest", digest).getResultList().stream().findFirst();
    }

    public void revoke(String digest, Instant now) {
        var guards = entities.createQuery(
                "select g from SessionGuardEntity g where g.tokenDigest = :digest", SessionGuardEntity.class)
                .setParameter("digest", digest).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        if (!guards.isEmpty()) {
            // Session revocation is an idempotent unique-key claim; JPQL has no ON CONFLICT form.
            entities.createNativeQuery("""
                    INSERT INTO public.session_revocation (session_id,revoked_at) VALUES (:id,:now)
                    ON CONFLICT (session_id) DO NOTHING
                    """).setParameter("id", guards.getFirst().sessionId)
                    .setParameter("now", Timestamp.from(now)).executeUpdate();
        }
    }

    public List<String> revokeAll(UUID accountId, Instant now) {
        // All login and credential writes serialize on the owning account row.
        // Bulk revocation uses the same atomic unique-key claim for every guarded session.
        List<UUID> revoked = entities.createNativeQuery("""
                INSERT INTO public.session_revocation (session_id,revoked_at)
                SELECT session_id,:now FROM public.session_guard WHERE account_id=:accountId ORDER BY session_id
                ON CONFLICT (session_id) DO NOTHING
                RETURNING session_id
                """, UUID.class).setParameter("accountId", accountId).setParameter("now", Timestamp.from(now))
                .getResultList();
        if (revoked.isEmpty()) {
            return List.of();
        }
        // The database revocation is authoritative and authentication stops at the absolute expiry,
        // so only sessions revoked by this call can still own a cache entry worth purging.
        return entities.createQuery("""
                select g.tokenDigest from SessionGuardEntity g
                where g.sessionId in :sessionIds and g.absoluteExpiresAt > :now
                """, String.class).setParameter("sessionIds", revoked).setParameter("now", now).getResultList();
    }
}
