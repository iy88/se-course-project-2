package io.github.iy88.project2.search.query;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Shared storage for one bounded keyword ranking. A scope owns one immutable record; later pages
 * and page jumps read the same ranking without recalling or fusing again.
 *
 * <p>The fingerprint covers only the stable query scope. Index generation and revision travel with
 * the record, so a newer index forces a cache miss without changing the key.
 */
public interface SearchSnapshotStore {
    int MAX_ITEMS = 100;

    /**
     * One published ranking, ordered best first. {@code items} is capped at the agreed Top N
     * bound; {@code revision} and {@code generation} record the index version the ranking was
     * built from, so a newer index never reuses a stale ranking.
     */
    record Snapshot(List<SearchCandidate> items, long revision, String generation) {
        public Snapshot {
            items = List.copyOf(items);
            Objects.requireNonNull(generation, "generation");
            if (generation.isBlank()) {
                throw new IllegalArgumentException("generation is required");
            }
            if (generation.indexOf('\n') >= 0 || generation.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("generation must be a single line");
            }
            if (revision < 0) {
                throw new IllegalArgumentException("revision must not be negative");
            }
        }
    }

    /** Atomically renews and returns only the ranking matching the current PostgreSQL version. */
    Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation);

    /** Publishes the candidate once and returns the snapshot that won the concurrent race. */
    Snapshot publish(String fingerprint, Snapshot candidate);
}
