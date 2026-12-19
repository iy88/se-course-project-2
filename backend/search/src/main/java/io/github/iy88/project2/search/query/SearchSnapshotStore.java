package io.github.iy88.project2.search.query;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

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

    /**
     * One build lease for a fingerprint, tagged with the requested index version. The owner token is random and carries
     * no caller or account identity, so concurrent callers share only the ranking scope.
     */
    record BuildLease(String fingerprint, long revision, String generation, String owner) {
        public BuildLease {
            fingerprint = validFingerprint(fingerprint);
            if (generation == null || generation.isBlank()) {
                throw new IllegalArgumentException("generation is required");
            }
            if (generation.indexOf('\n') >= 0 || generation.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("generation must be a single line");
            }
            if (revision < 0) {
                throw new IllegalArgumentException("revision must not be negative");
            }
            if (owner == null || owner.isBlank()) {
                throw new IllegalArgumentException("owner is required");
            }
        }
    }

    /** Atomically renews and returns only the ranking matching the current PostgreSQL version. */
    Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation);

    /** Publishes the candidate once and returns the snapshot that won the concurrent race. */
    Snapshot publish(String fingerprint, Snapshot candidate);

    /**
     * Tries to become the single builder for one fingerprint across index revisions. Empty means another
     * caller owns that build. The default keeps stores without cross-instance coalescence usable.
     */
    default Optional<BuildLease> tryAcquireBuild(String fingerprint, long revision, String generation) {
        return Optional.of(new BuildLease(fingerprint, revision, generation, UUID.randomUUID().toString()));
    }

    /**
     * Waits a bounded time for the matching ranking to be published. Empty means the lease ended
     * without publishing, so another caller may claim the build. A wait timeout or storage outage
     * throws SearchExceptions.SearchUnavailable and must not start another build.
     */
    default Optional<Snapshot> awaitBuild(String fingerprint, long revision, String generation) {
        return Optional.empty();
    }

    default Optional<Snapshot> awaitBuild(String fingerprint, long revision, String generation,
            long searchDeadlineNanos) {
        return awaitBuild(fingerprint, revision, generation);
    }

    /** Publishes an owner failure so waiting requests do not repeat a possible provider call. */
    default void failBuild(BuildLease lease) {
        releaseBuild(lease);
    }

    /** Releases the build lease only while the random owner token still matches. */
    default void releaseBuild(BuildLease lease) {
    }

    private static String validFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            throw new IllegalArgumentException("fingerprint is required");
        }
        if (fingerprint.indexOf('{') >= 0 || fingerprint.indexOf('}') >= 0) {
            throw new IllegalArgumentException("fingerprint must not contain hash-tag braces");
        }
        return fingerprint;
    }
}
