package io.github.iy88.project2.qa.stream;

import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Bounded, idempotent cleanup of expired contiguous stream-event prefixes. */
public final class StreamRetentionService {
    private final StreamRepository repository;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final Duration retention;
    private final int sessionLimit;
    private final int eventsPerSession;

    public StreamRetentionService(StreamRepository repository, TransactionOperations transactions,
            Clock clock, Duration retention, int sessionLimit, int eventsPerSession) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.transactions = Objects.requireNonNull(transactions, "transactions is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.retention = Objects.requireNonNull(retention, "retention is required");
        if (retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("retention must be positive");
        }
        if (sessionLimit < 1 || eventsPerSession < 1) {
            throw new IllegalArgumentException("retention bounds must be positive");
        }
        this.sessionLimit = sessionLimit;
        this.eventsPerSession = eventsPerSession;
    }

    public int pruneExpiredOnce() {
        Instant cutoff = clock.instant().minus(retention);
        Integer removed = transactions.execute(status -> {
            List<UUID> sessions = repository.expiredSessions(cutoff, sessionLimit);
            int total = 0;
            for (UUID sessionId : sessions) {
                total += repository.pruneExpiredPrefix(sessionId, cutoff, eventsPerSession);
            }
            return total;
        });
        return removed == null ? 0 : removed;
    }
}
