package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;

import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional boundary for learning visit rows. The caller must run the race recovery in a new
 * transaction, because a unique-constraint violation aborts the transaction that hit it.
 */
@Service
public class LearningVisitStore {
    private final LearningRepository repository;

    private final SemanticEventOutbox semanticEvents;

    LearningVisitStore(LearningRepository repository) {
        this(repository, null);
    }

    @Autowired
    public LearningVisitStore(LearningRepository repository, @Nullable SemanticEventOutbox semanticEvents) {
        this.repository = repository;
        this.semanticEvents = semanticEvents;
    }

    @Transactional(readOnly = true)
    public Optional<LearningVisitEntity> find(UUID accountId, UUID visitId) {
        return repository.findVisit(accountId, visitId);
    }

    @Transactional
    public void insert(LearningVisitEntity visit) {
        repository.insertVisit(visit);
        if (visit.isReading() && visit.sectionId() != null && semanticEvents != null) {
            semanticEvents.learningConfirmed(visit.accountId(), visit.eventId().toString(), visit.occurredAt());
        }
    }
}
