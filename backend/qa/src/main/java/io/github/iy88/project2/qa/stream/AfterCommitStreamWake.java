package io.github.iy88.project2.qa.stream;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Objects;
import java.util.UUID;

/** Defers wake publication until after commit; wake failures never roll back committed data. */
public final class AfterCommitStreamWake {
    private final StreamWakePublisher publisher;

    public AfterCommitStreamWake(StreamWakePublisher publisher) {
        this.publisher = Objects.requireNonNull(publisher, "publisher is required");
    }

    public void schedule(UUID sessionId, long throughSeq) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishSafely(sessionId, throughSeq);
                }
            });
        } else {
            publishSafely(sessionId, throughSeq);
        }
    }

    private void publishSafely(UUID sessionId, long throughSeq) {
        try {
            publisher.publish(sessionId, throughSeq);
        } catch (RuntimeException ignored) {
            // The database remains authoritative; lost hints are recovered by bounded PG catch-up.
        }
    }
}
