package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AcceptanceTransactionTest {
    @Test
    void unknownCommitAfterOutboundCallNeverReplaysWork() {
        var transaction = new TransactionTemplate(new AmbiguousCommitManager());
        AtomicInteger outbound = new AtomicInteger();
        assertThatThrownBy(() -> AcceptanceTransaction.execute(transaction, outbound::incrementAndGet))
                .isInstanceOf(TransactionSystemException.class);
        assertThat(outbound).hasValue(1);
    }

    private static final class AmbiguousCommitManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            throw new TransactionSystemException("Unknown commit outcome", new SQLException("conflict", "40001"));
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            throw new AssertionError("Rollback has not been confirmed");
        }
    }
}
