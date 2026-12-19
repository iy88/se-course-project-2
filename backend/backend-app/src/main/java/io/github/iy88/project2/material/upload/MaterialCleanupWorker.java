package io.github.iy88.project2.material.upload;

import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Processes durable cleanup intents. Deletion is idempotent, so a crash between the provider delete
 * and the local status write only repeats the same delete on the next scan.
 */
@Component
public class MaterialCleanupWorker {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialCleanupWorker.class);
    private final int batchSize;

    private final MaterialCleanups cleanups;

    public MaterialCleanupWorker(MaterialCleanups cleanups,
            @Value("${MATERIAL_CLEANUP_SCAN_BATCH_SIZE:8}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("Scan batch size must be positive.");
        }
        this.batchSize = batchSize;
        this.cleanups = cleanups;
    }

    @Scheduled(fixedDelayString = "${MATERIAL_CLEANUP_SCAN_INTERVAL_MS:5000}")
    public void scan() {
        List<MaterialObjectEntity> pending = cleanups.pending(batchSize);
        for (MaterialObjectEntity object : pending) {
            try {
                cleanups.delete(object);
                cleanups.markDeleted(object.id());
            } catch (IOException failure) {
                LOG.warn("Material object cleanup will retry ({})", failure.getClass().getSimpleName());
            } catch (RuntimeException failure) {
                LOG.warn("Material object cleanup could not complete ({})",
                        failure.getClass().getSimpleName());
            }
        }
    }
}
