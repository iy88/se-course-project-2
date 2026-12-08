package io.github.iy88.project2.postgresql;

import java.util.function.Supplier;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class SpringTransactionRunner implements TransactionRunner {

    private final TransactionTemplate template;

    public SpringTransactionRunner(PlatformTransactionManager transactionManager) {
        template = new TransactionTemplate(transactionManager);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Message transaction must own its commit boundary");
        }
        return template.execute(status -> {
            if (!status.isNewTransaction()) {
                throw new IllegalStateException("Message transaction must own its commit boundary");
            }
            return work.get();
        });
    }
}
