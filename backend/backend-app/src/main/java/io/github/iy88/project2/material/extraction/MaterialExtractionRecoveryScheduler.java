package io.github.iy88.project2.material.extraction;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scheduler role entry that only re-dispatches eligible extraction tasks. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
public class MaterialExtractionRecoveryScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialExtractionRecoveryScheduler.class);
    private final MaterialExtractionRecovery recovery;
    private final Clock clock;
    private final int batchSize;

    public MaterialExtractionRecoveryScheduler(MaterialExtractionRecovery recovery, Clock clock,
            @Value("${MATERIAL_EXTRACTION_SCAN_BATCH_SIZE:4}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Scan batch size must be positive.");
        }
        this.recovery = recovery;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${MATERIAL_EXTRACTION_SCAN_INTERVAL_MS:5000}")
    public void recover() {
        Instant now = clock.instant();
        List<UUID> candidates;
        try {
            candidates = recovery.candidates(now, batchSize);
        } catch (RuntimeException failure) {
            LOG.warn("Material extraction recovery could not read candidates ({})",
                    failure.getClass().getSimpleName());
            return;
        }
        for (UUID versionId : candidates) {
            try {
                recovery.recover(versionId, now);
            } catch (RuntimeException failure) {
                LOG.warn("Material extraction recovery failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
