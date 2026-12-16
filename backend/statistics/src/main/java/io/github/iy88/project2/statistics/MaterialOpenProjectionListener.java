package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Turns a committed material-open write hint into a nonblocking asynchronous wake. The event is
 * delivered only after the producer transaction commits and carries no data; the worker reads the
 * committed feed through {@link LearningPorts.MaterialOpenFacts} and relies on the persisted cursor.
 */
@Component
class MaterialOpenProjectionListener {
    private final MaterialOpenProjectionWorker worker;

    MaterialOpenProjectionListener(MaterialOpenProjectionWorker worker) {
        this.worker = worker;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = false)
    void materialOpenWritten(LearningPorts.MaterialOpenWritten event) {
        worker.wake();
    }
}
