package io.github.iy88.project2.postgresql;

import java.sql.PreparedStatement;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Dedicated database-notification boundary. PostgreSQL LISTEN/NOTIFY has no JPQL equivalent;
 * the notify statement is parameterless and runs on the current transaction's connection.
 */
public final class PostgresOutboxNotification {
    private final EntityManager entities;

    public PostgresOutboxNotification(EntityManager entities) {
        this.entities = entities;
    }

    public void outboxChanged() {
        // PostgreSQL folds identical notifications within a commit. Keep the first one on
        // the writing connection and skip repeats only in this Spring transaction.
        boolean scoped = TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive();
        if (scoped && TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(sync -> sync instanceof Sent sent && sent.sender == this)) {
            return;
        }
        entities.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT pg_notify(?, '')")) {
                statement.setString(1, PostgresNotificationChannels.OUTBOX);
                statement.execute();
            }
        });
        if (scoped) {
            TransactionSynchronizationManager.registerSynchronization(new Sent(this));
        }
    }

    private static final class Sent implements TransactionSynchronization {
        private PostgresOutboxNotification sender;

        Sent(PostgresOutboxNotification sender) {
            this.sender = sender;
        }

        @Override
        public void savepointRollback(Object savepoint) {
            // The first NOTIFY may have been rolled back. Another is harmless if it survived.
            sender = null;
        }
    }
}
