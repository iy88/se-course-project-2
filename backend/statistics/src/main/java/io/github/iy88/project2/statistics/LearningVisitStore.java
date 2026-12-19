package io.github.iy88.project2.statistics;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional boundary for learning visit rows. The caller must run the race recovery in a new
 * transaction, because a unique-constraint violation aborts the transaction that hit it.
 */
@Service
public class LearningVisitStore {
    private final LearningRepository repository;

    public LearningVisitStore(LearningRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<LearningVisitEntity> find(UUID accountId, UUID visitId) {
        return repository.findVisit(accountId, visitId);
    }

    @Transactional
    public void insert(LearningVisitEntity visit) {
        repository.insertVisit(visit);
    }
}
