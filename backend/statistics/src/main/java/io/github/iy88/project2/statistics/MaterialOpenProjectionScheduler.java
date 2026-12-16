package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Production polling entry for material-open projection. Each batch is its own transaction in the
 * projector; failures are logged and retried from the durable cursor on the next scheduled poll.
 */
@Component
class MaterialOpenProjectionScheduler {
    private static final int MAX_BATCHES_PER_POLL = 10;
    private static final Logger LOGGER = LoggerFactory.getLogger(MaterialOpenProjectionScheduler.class);

    private final MaterialOpenProjector projector;
    private final ObjectProvider<LearningPorts.MaterialOpenFacts> facts;

    MaterialOpenProjectionScheduler(MaterialOpenProjector projector,
            ObjectProvider<LearningPorts.MaterialOpenFacts> facts) {
        this.projector = projector;
        this.facts = facts;
    }

    @Scheduled(fixedDelay = 1_000)
    void poll() {
        if (facts.getIfAvailable() == null) {
            return;
        }
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_POLL; batch++) {
                if (!projector.projectNextBatch().pageProcessed()) {
                    return;
                }
            }
        } catch (RuntimeException failure) {
            LOGGER.warn("Material open projection poll failed; retrying from the persisted cursor.", failure);
        }
    }
}
