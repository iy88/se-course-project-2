package io.github.iy88.project2.statistics;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovery polling entry for material-open projection. Committed write events wake the worker
 * asynchronously; this slower poll only recovers missed hints, failures, and restarts from the
 * persisted cursor.
 */
@Component
class MaterialOpenProjectionScheduler {
    private final MaterialOpenProjectionWorker worker;

    MaterialOpenProjectionScheduler(MaterialOpenProjectionWorker worker) {
        this.worker = worker;
    }

    @Scheduled(fixedDelayString = "${MATERIAL_OPEN_PROJECTION_RECOVERY_INTERVAL_MS:30000}")
    void poll() {
        worker.wake();
    }
}
