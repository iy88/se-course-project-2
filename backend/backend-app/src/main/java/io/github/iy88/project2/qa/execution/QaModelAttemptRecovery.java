package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.model.QaModelCalls;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

/** Finalizes abandoned provider attempts when a worker receives a recovery hint. */
final class QaModelAttemptRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(QaModelAttemptRecovery.class);
    private final QaModelCalls calls;

    QaModelAttemptRecovery(QaModelCalls calls) {
        this.calls = Objects.requireNonNull(calls);
    }

    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        recover();
    }

    int recover() {
        try {
            return calls.recoverExpired();
        } catch (RuntimeException failure) {
            LOG.warn("QA model attempt recovery deferred ({})", failure.getClass().getSimpleName());
            return 0;
        }
    }
}
