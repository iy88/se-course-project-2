package io.github.iy88.project2.search.index;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Runs side effects only after the surrounding transaction commits, isolating their failures. */
final class IndexPostCommit {
    private static final Logger LOG = LoggerFactory.getLogger(IndexPostCommit.class);

    private IndexPostCommit() {
    }

    static void run(String action, Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safely(action, work);
                }
            });
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            safely(action, work);
        }
    }

    private static void safely(String action, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            LOG.warn("Post-commit {} failed ({})", action, failure.getClass().getSimpleName());
        }
    }
}
