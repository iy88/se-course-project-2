package io.github.iy88.project2.http;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import java.time.Instant;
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
            var id = guards.getFirst().sessionId;
            if (entities.find(SessionRevocationEntity.class, id) == null) {
                entities.persist(new SessionRevocationEntity(id, now));
            }
        }
    }
}
