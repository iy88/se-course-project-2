package io.github.iy88.project2.core.async.outbox;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Ownership fence for the single scheduler that may dequeue and publish outbox rows. Implementations
 * bind the check and transactional writeback to the same database session that holds the publisher
 * advisory lock. The publish guard also coordinates handoff while a broker send is in flight.
 */
public interface OutboxOwnership {

    /** Throws when this process no longer holds the publisher lock. */
    void requireOwned();

    /**
     * Runs work on the lock-owning database session and returns only after the transaction commits.
     * A lost session must fail without returning a committed result.
     */
    <T> T inOwnedTransaction(OwnedWork<T> work);

    /** Runs broker publication only while ownership is held before and after the send. */
    default PublishOutcome publish(PublishWork work) throws InterruptedException {
        Objects.requireNonNull(work, "work");
        requireOwned();
        PublishOutcome outcome = work.send();
        requireOwned();
        return outcome;
    }

    @FunctionalInterface
    interface PublishWork {
        PublishOutcome send() throws InterruptedException;
    }

    /** Returns the unrestricted no-op ownership used by explicitly single-owner callers and tests. */
    static OutboxOwnership unrestricted() {
        return Unrestricted.INSTANCE;
    }

    @FunctionalInterface
    interface OwnedWork<T> {
        T execute(Connection connection) throws SQLException;
    }

    final class OwnershipLostException extends RuntimeException {
        public OwnershipLostException(String message) {
            super(message);
        }

        public OwnershipLostException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    enum Unrestricted implements OutboxOwnership {
        INSTANCE;

        @Override
        public void requireOwned() {
            // Explicit single-owner tests use this implementation without a database lock session.
        }

        @Override
        public <T> T inOwnedTransaction(OwnedWork<T> work) {
            Objects.requireNonNull(work, "work");
            throw new UnsupportedOperationException("Unrestricted ownership has no owned database session");
        }
    }
}
