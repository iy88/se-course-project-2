package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Projects committed material open facts into the learning read model. The material slice owns the
 * facts; replays are ignored by event identity.
 */
@Service
public class MaterialOpenProjector {
    private static final int PAGE_SIZE = 200;

    private final LearningRepository repository;
    private final ObjectProvider<LearningPorts.MaterialOpenFacts> facts;

    public MaterialOpenProjector(LearningRepository repository, ObjectProvider<LearningPorts.MaterialOpenFacts> facts) {
        this.repository = repository;
        this.facts = facts;
    }

    @Transactional
    public int projectPending() {
        LearningPorts.MaterialOpenFacts source = facts.getIfAvailable();
        if (source == null) {
            throw new LearningFailure(503, "LEARNING_UNAVAILABLE", "Material access facts are unavailable.");
        }
        int applied = 0;
        String cursor = null;
        while (true) {
            LearningPorts.MaterialOpenPage page = source.readCommitted(cursor, PAGE_SIZE);
            for (LearningPorts.MaterialOpen fact : page.items()) {
                if (!repository.materialOpenExists(fact.eventId())) {
                    repository.insertMaterialOpen(new MaterialOpenEntity(fact));
                    applied++;
                }
            }
            cursor = page.nextCursor();
            if (cursor == null || page.items().isEmpty()) {
                return applied;
            }
        }
    }
}
