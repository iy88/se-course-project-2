package io.github.iy88.project2.statistics;

import io.github.iy88.project2.core.async.runtime.RecoveryRequested;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Worker compensation hint. A recovery prompt carries no data; the worker rechecks the committed
 * feed from the persisted checkpoint in a bounded asynchronous run.
 */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class MaterialOpenProjectionListener {
    private final MaterialOpenProjectionWorker worker;

    MaterialOpenProjectionListener(MaterialOpenProjectionWorker worker) {
        this.worker = worker;
    }

    @EventListener
    void recoveryRequested(RecoveryRequested event) {
        worker.wake();
    }
}
