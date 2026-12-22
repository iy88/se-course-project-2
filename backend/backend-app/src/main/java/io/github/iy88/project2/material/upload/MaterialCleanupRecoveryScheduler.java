package io.github.iy88.project2.material.upload;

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

/** Scheduler role entry that only re-dispatches pending object cleanup tasks. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
public class MaterialCleanupRecoveryScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialCleanupRecoveryScheduler.class);
    private final MaterialCleanupRecovery recovery;
    private final Clock clock;
    private final int batchSize;

    public MaterialCleanupRecoveryScheduler(MaterialCleanupRecovery recovery, Clock clock,
            @Value("${MATERIAL_CLEANUP_SCAN_BATCH_SIZE:16}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Scan batch size must be positive.");
        }
        this.recovery = recovery;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${MATERIAL_CLEANUP_SCAN_INTERVAL_MS:5000}")
    public void recover() {
        Instant now = clock.instant();
        List<UUID> candidates;
        try {
            candidates = recovery.candidates(now, batchSize);
        } catch (RuntimeException failure) {
            LOG.warn("Material cleanup recovery could not read candidates ({})",
                    failure.getClass().getSimpleName());
            return;
        }
        for (UUID objectId : candidates) {
            try {
                recovery.recover(objectId, now);
            } catch (RuntimeException failure) {
                LOG.warn("Material cleanup recovery failed ({})", failure.getClass().getSimpleName());
            }
        }
    }
}
