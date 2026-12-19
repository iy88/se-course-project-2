package io.github.iy88.project2.qa.generation;

import java.util.Objects;

/** Scheduler-facing adapter for delayed deadline messages and recovery scans. */
public final class GenerationTimeoutScanner {
    private final GenerationWorker worker;

    public GenerationTimeoutScanner(GenerationWorker worker) {
        this.worker = Objects.requireNonNull(worker);
    }

    public GenerationWorker.ProcessingOutcome handleDeadline(GenerationPayloads.Deadline deadline) {
        return worker.processDeadline(deadline);
    }

    public int scan(int limit) {
        return worker.scanTimeouts(limit);
    }
}
