package io.github.iy88.project2.search.query;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared storage for one bounded keyword ranking. A snapshot is immutable for the lifetime of its
 * {@code searchId}; subsequent pages and page jumps read the same ranking without recalling or
 * fusing again.
 *
 * <p>The fingerprint covers only the stable query scope and ranking version. Index generation and
 * revision travel with each snapshot, so a newer index forces a cache miss without changing the
 * key.
 */
public interface SearchSnapshotStore {

    /**
     * One published ranking, ordered best first. {@code items} is capped at the agreed Top N
     * bound; {@code searchId} identifies this exact ranking so stale checks cannot delete a newer
     * publication. {@code revision} and {@code generation} record the index version the ranking was
     * built from, so a newer index never reuses a stale ranking.
     */
    record Snapshot(UUID searchId, List<SearchCandidate> items, long revision, String generation) {
        public Snapshot {
            Objects.requireNonNull(searchId, "searchId");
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

    /** Returns the newest live snapshot for the fingerprint, or empty when it expired or was evicted. */
    Optional<Snapshot> find(String fingerprint);

    /**
     * Returns one exact snapshot in the same fingerprint scope. Superseded snapshots remain
     * addressable until their original TTL expires.
     */
    Optional<Snapshot> findById(String fingerprint, UUID searchId);

    /** Publishes the candidate once and returns the snapshot that won the concurrent race. */
    Snapshot publish(String fingerprint, Snapshot candidate);

    /** Deletes the exact snapshot and the latest pointer only while it still points at it. */
    void invalidate(String fingerprint, UUID searchId);
}
