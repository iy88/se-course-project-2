package io.github.iy88.project2.material.version;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialCreateRequestRepository {
    private final EntityManager em;

    public MaterialCreateRequestRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialCreateRequestEntity> find(UUID issuerId, UUID requestId) {
        return Optional.ofNullable(em.find(MaterialCreateRequestEntity.class,
                new MaterialCreateRequestKey(issuerId, requestId)));
    }

    public void persist(MaterialCreateRequestEntity entity) {
        em.persist(entity);
    }
}
