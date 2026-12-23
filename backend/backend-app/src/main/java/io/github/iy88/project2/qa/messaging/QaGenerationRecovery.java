package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

/** Resumes overdue QA generation and title work from the worker recovery hint. */
final class QaGenerationRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(QaGenerationRecovery.class);
    private final GenerationTimeoutScanner scanner;
    private final QaTitleWorker titleWorker;
    private final int limit;

    QaGenerationRecovery(GenerationTimeoutScanner scanner, QaTitleWorker titleWorker, int limit) {
        this.scanner = Objects.requireNonNull(scanner);
        this.titleWorker = Objects.requireNonNull(titleWorker);
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("QA_GENERATION_RECOVERY_SCAN_LIMIT must be between 1 and 1000");
        }
        this.limit = limit;
    }

    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        recoverGenerations();
        try {
            titleWorker.recover(limit, event.recoveryEpoch());
        } catch (RuntimeException failure) {
            LOG.warn("QA title recovery deferred ({})", failure.getClass().getSimpleName());
        }
    }

    private void recoverGenerations() {
        try {
            scanner.scan(limit);
        } catch (RuntimeException failure) {
            LOG.warn("QA generation recovery deferred ({})", failure.getClass().getSimpleName());
        }
    }
}
