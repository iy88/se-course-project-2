package io.github.iy88.project2.material.upload;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialUploadTicketRepository {
    private final EntityManager em;

    public MaterialUploadTicketRepository(EntityManager em) {
        this.em = em;
    }

    public Optional<MaterialUploadTicketEntity> find(UUID id, boolean lock) {
        return Optional.ofNullable(em.find(MaterialUploadTicketEntity.class, id,
                lock ? LockModeType.PESSIMISTIC_WRITE : LockModeType.NONE));
    }

    public void persist(MaterialUploadTicketEntity entity) {
        em.persist(entity);
    }
}
