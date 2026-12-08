package io.github.iy88.project2.http;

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
class SessionGuardStore {
    private final EntityManager entities;

    SessionGuardStore(EntityManagerFactory factory) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
    }

    void insert(SessionGuardEntity guard) {
        entities.persist(guard);
    }

    Optional<SessionGuardEntity> findActive(String digest) {
        return entities.createQuery("""
                select g from SessionGuardEntity g where g.tokenDigest = :digest and not exists (
                    select r.sessionId from SessionRevocationEntity r where r.sessionId = g.sessionId
                )
                """, SessionGuardEntity.class).setParameter("digest", digest).getResultList().stream().findFirst();
    }

    void revoke(String digest, Instant now) {
        var guards = entities.createQuery(
                "select g from SessionGuardEntity g where g.tokenDigest = :digest", SessionGuardEntity.class)
                .setParameter("digest", digest).setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
        if (!guards.isEmpty()) {
            entities.createNativeQuery("""
                    INSERT INTO public.session_revocation (session_id,revoked_at) VALUES (:id,:now)
                    ON CONFLICT (session_id) DO NOTHING
                    """).setParameter("id", guards.getFirst().sessionId)
                    .setParameter("now", Timestamp.from(now)).executeUpdate();
        }
    }

    List<String> revokeAll(UUID accountId, Instant now) {
        // All login and credential writes serialize on the owning account row.
        List<String> digests = entities.createQuery("""
                select g.tokenDigest from SessionGuardEntity g where g.accountId = :accountId
                """, String.class).setParameter("accountId", accountId).getResultList();
        entities.createNativeQuery("""
                INSERT INTO public.session_revocation (session_id,revoked_at)
                SELECT session_id,:now FROM public.session_guard WHERE account_id=:accountId ORDER BY session_id
                ON CONFLICT (session_id) DO NOTHING
                """).setParameter("accountId", accountId).setParameter("now", Timestamp.from(now)).executeUpdate();
        return digests;
    }
}
