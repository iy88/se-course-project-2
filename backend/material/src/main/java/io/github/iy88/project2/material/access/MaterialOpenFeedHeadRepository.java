package io.github.iy88.project2.material.access;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

@Repository
public class MaterialOpenFeedHeadRepository {
    private final EntityManager em;

    public MaterialOpenFeedHeadRepository(EntityManager em) {
        this.em = em;
    }

    public MaterialOpenFeedHeadEntity lock() {
        MaterialOpenFeedHeadEntity head = em.find(MaterialOpenFeedHeadEntity.class, (short) 1,
                LockModeType.PESSIMISTIC_WRITE);
        if (head == null) {
            throw new IllegalStateException("Missing material open feed head row.");
        }
        return head;
    }
}
