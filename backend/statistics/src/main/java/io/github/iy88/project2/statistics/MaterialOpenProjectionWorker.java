package io.github.iy88.project2.statistics;

import java.util.UUID;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Coalesces material-open wake hints into bounded asynchronous projection runs. At most one task
 * is active or queued; a hint or continuation arriving during a run triggers one more run after
 * the current bounded batch window finishes. The persisted cursor remains the durable source of
 * progress after failures, restarts, or rejected wakes.
 */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public class MaterialOpenProjectionWorker {
    static final int MAX_BATCHES_PER_RUN = 10;
    private static final Logger LOGGER = LoggerFactory.getLogger(MaterialOpenProjectionWorker.class);

    private final MaterialOpenProjector projector;
    private final Executor executor;
    private final Object monitor = new Object();
    private boolean active;
    private boolean wakePending;

    public MaterialOpenProjectionWorker(MaterialOpenProjector projector,
            @Qualifier(MaterialOpenProjectionConfiguration.EXECUTOR_BEAN) Executor executor) {
        this.projector = projector;
        this.executor = executor;
    }

    public void wake() {
        boolean dispatch;
        synchronized (monitor) {
            wakePending = true;
            dispatch = !active;
            if (dispatch) {
                active = true;
            }
        }
        if (dispatch) {
            submit();
        }
    }

    /**
     * Projects the delivered fact in the caller's transaction so a consumer receipt and its
     * projection commit together before the broker delivery is acknowledged.
     */
    public void projectNow(UUID eventId) {
        projector.projectFact(eventId);
    }

    private void submit() {
        try {
            executor.execute(this::run);
        } catch (RuntimeException rejected) {
            synchronized (monitor) {
                active = false;
                wakePending = true;
            }
            LOGGER.warn("Material open projection wake was rejected; recovery will retry from the persisted cursor.",
                    rejected);
        }
    }

    private void run() {
        boolean hitBatchLimit = false;
        try {
            synchronized (monitor) {
                // Hints received before this run starts are covered by reading the committed feed now.
                wakePending = false;
            }
            for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
                try {
                    if (!projector.projectNextBatch().pageProcessed()) {
                        break;
                    }
                } catch (RuntimeException failure) {
                    LOGGER.warn("Material open projection run failed; retrying from the persisted cursor.", failure);
                    break;
                }
                if (batch == MAX_BATCHES_PER_RUN - 1) {
                    hitBatchLimit = true;
                }
            }
        } finally {
            boolean dispatch;
            synchronized (monitor) {
                if (hitBatchLimit) {
                    wakePending = true;
                }
                dispatch = wakePending;
                wakePending = false;
                if (!dispatch) {
                    active = false;
                }
            }
            if (dispatch) {
                submit();
            }
        }
    }
}
