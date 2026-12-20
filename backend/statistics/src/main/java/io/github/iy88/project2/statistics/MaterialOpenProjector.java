package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Projects one bounded page of committed material open facts into the learning read model. The
 * material slice owns the facts; replays are ignored by event identity. The projection rows and
 * the durable source cursor commit in the same transaction.
 */
@Service
public class MaterialOpenProjector {
    private static final int PAGE_SIZE = 200;

    private final LearningRepository repository;
    private final LearningPorts.MaterialOpenFacts facts;

    public MaterialOpenProjector(LearningRepository repository, LearningPorts.MaterialOpenFacts facts) {
        this.repository = repository;
        this.facts = facts;
    }

    /** Result of one bounded batch; a nonempty page advances the checkpoint even when all events replay. */
    public record BatchResult(boolean pageProcessed, int applied) { }

    @Transactional
    public BatchResult projectNextBatch() {
        MaterialOpenCheckpointEntity checkpoint = repository.lockMaterialOpenCheckpoint();
        String cursor = checkpoint.materialOpenFeedCursor();
        LearningPorts.MaterialOpenPage page = facts.readCommitted(cursor, PAGE_SIZE);
        if (page == null || page.items() == null) {
            throw new IllegalStateException("Material open facts returned an invalid page.");
        }
        if (page.items().isEmpty()) {
            return new BatchResult(false, 0);
        }
        String nextCursor = page.nextCursor();
        if (nextCursor == null || nextCursor.isBlank()) {
            throw new IllegalStateException("Material open facts returned a nonempty page without a cursor.");
        }
        if (nextCursor.equals(cursor)) {
            throw new IllegalStateException("Material open facts returned a nonempty page without advancing the cursor.");
        }
        int applied = project(page.items());
        checkpoint.advanceCursor(nextCursor, Instant.now());
        return new BatchResult(true, applied);
    }

    @Transactional
    public void projectFact(UUID eventId) {
        // The feed scan and broker consumers share this row lock when inserting projections.
        repository.lockMaterialOpenCheckpoint();
        if (!repository.materialOpenEventIds(List.of(eventId)).isEmpty()) {
            return;
        }
        LearningPorts.MaterialOpen fact = facts.findCommitted(eventId)
                .orElseThrow(() -> new IllegalStateException("Material open fact is unavailable."));
        repository.insertMaterialOpen(new MaterialOpenEntity(fact));
    }

    private int project(List<LearningPorts.MaterialOpen> items) {
        List<UUID> eventIds = new ArrayList<>(items.size());
        for (LearningPorts.MaterialOpen fact : items) {
            eventIds.add(fact.eventId());
        }
        Set<UUID> seen = new HashSet<>(repository.materialOpenEventIds(eventIds));
        int applied = 0;
        for (LearningPorts.MaterialOpen fact : items) {
            if (seen.add(fact.eventId())) {
                repository.insertMaterialOpen(new MaterialOpenEntity(fact));
                applied++;
            }
        }
        return applied;
    }
}
