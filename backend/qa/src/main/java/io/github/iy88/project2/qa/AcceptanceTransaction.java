package io.github.iy88.project2.qa;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Only the database write phase of generation intake is safe to replay. */
final class AcceptanceTransaction implements TransactionSynchronization {
    private boolean rolledBack;

    @Override
    public void afterCompletion(int status) {
        rolledBack = status == STATUS_ROLLED_BACK;
    }

    static <T> T execute(TransactionTemplate transaction, Supplier<T> work) {
        AcceptanceTransaction completion = new AcceptanceTransaction();
        try {
            return transaction.execute(status -> {
                if (status.isNewTransaction() && TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(completion);
                }
                return work.get();
            });
        } catch (RuntimeException failure) {
            if (completion.rolledBack && retryable(failure)) {
                throw new RolledBackConflict(failure);
            }
            throw failure;
        }
    }

    private static boolean retryable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return "40P01".equals(sql.getSQLState()) || "40001".equals(sql.getSQLState());
            }
        }
        return false;
    }

    static final class RolledBackConflict extends RuntimeException {
        private RolledBackConflict(RuntimeException cause) {
            super(cause);
        }

        void awaitRetry(int attempt) {
            if (attempt > 0) {
                throw exhausted();
            }
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(10, 51));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw exhausted();
            }
        }

        private QaFailure exhausted() {
            var failure = new QaFailure(503, "TRANSACTION_RETRY_EXHAUSTED", "事务冲突，请稍后重试。");
            failure.initCause(this);
            return failure;
        }
    }
}
