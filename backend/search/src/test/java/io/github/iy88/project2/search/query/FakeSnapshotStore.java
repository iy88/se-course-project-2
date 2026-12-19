package io.github.iy88.project2.search.query;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Process-local store double that mirrors the shared contract: one immutable record per
 * fingerprint scope, replaced only by a winning index version.
 */
final class FakeSnapshotStore implements SearchSnapshotStore {
    private final Map<String, SearchSnapshotStore.Snapshot> records = new HashMap<>();
    private final Map<String, Lease> leases = new HashMap<>();
    Runnable onHit = () -> { };
    Runnable onTryAcquire = () -> { };
    int renewals;
    long leaseTtlMillis = 300_000L;
    long waitTimeoutMillis = 2_000L;
    private boolean fail;

    @Override
    public synchronized Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation) {
        checkAvailable();
        Snapshot found = records.get(fingerprint);
        if (found == null || found.revision() != revision || !found.generation().equals(generation)) {
            return Optional.empty();
        }
        renewals++;
        onHit.run();
        return Optional.of(found);
    }

    @Override
    public synchronized SearchSnapshotStore.Snapshot publish(String fingerprint,
            SearchSnapshotStore.Snapshot candidate) {
        checkAvailable();
        SearchSnapshotStore.Snapshot bounded = bounded(candidate);
        SearchSnapshotStore.Snapshot current = records.get(fingerprint);
        if (current != null && !wins(bounded, current)) {
            return current;
        }
        records.put(fingerprint, bounded);
        notifyAll();
        return bounded;
    }

    @Override
    public synchronized Optional<BuildLease> tryAcquireBuild(String fingerprint, long revision, String generation) {
        checkAvailable();
        onTryAcquire.run();
        String key = fingerprint;
        Lease current = leases.get(key);
        if (current != null && current.expiresAtNanos > System.nanoTime()) {
            return Optional.empty();
        }
        BuildLease lease = new BuildLease(fingerprint, revision, generation, UUID.randomUUID().toString());
        leases.put(key, new Lease(lease.owner(), System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(leaseTtlMillis)));
        return Optional.of(lease);
    }

    @Override
    public synchronized Optional<Snapshot> awaitBuild(String fingerprint, long revision, String generation) {
        String key = fingerprint;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeoutMillis);
        while (true) {
            checkAvailable();
            Snapshot found = records.get(fingerprint);
            if (found != null && found.revision() == revision && found.generation().equals(generation)) {
                renewals++;
                onHit.run();
                return Optional.of(found);
            }
            Lease lease = leases.get(key);
            if (lease == null || lease.expiresAtNanos <= System.nanoTime()) {
                return Optional.empty();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new SearchExceptions.SearchUnavailable();
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new SearchExceptions.SearchUnavailable(interrupted);
            }
        }
    }

    @Override
    public synchronized void releaseBuild(BuildLease lease) {
        if (lease == null) {
            throw new IllegalArgumentException("build lease is required");
        }
        checkAvailable();
        String key = lease.fingerprint();
        Lease current = leases.get(key);
        if (current != null && current.owner.equals(lease.owner())) {
            leases.remove(key);
            notifyAll();
        }
    }

    private static boolean wins(SearchSnapshotStore.Snapshot candidate, SearchSnapshotStore.Snapshot current) {
        return candidate.revision() > current.revision()
                || (candidate.revision() == current.revision()
                        && !candidate.generation().equals(current.generation()));
    }

    private void checkAvailable() {
        if (fail) {
            throw new SearchExceptions.SearchUnavailable();
        }
    }

    private static SearchSnapshotStore.Snapshot bounded(SearchSnapshotStore.Snapshot candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("snapshot candidate is required");
        }
        if (candidate.items().size() <= MAX_ITEMS) {
            return candidate;
        }
        return new SearchSnapshotStore.Snapshot(
                List.copyOf(candidate.items().subList(0, MAX_ITEMS)), candidate.revision(), candidate.generation());
    }

    void fail() {
        fail = true;
    }

    synchronized void expireAll() {
        records.clear();
        notifyAll();
    }

    synchronized List<SearchCandidate> cached() {
        return records.values().stream().flatMap(snapshot -> snapshot.items().stream()).toList();
    }

    synchronized int records() {
        return records.size();
    }

    synchronized int activeLeases() {
        long now = System.nanoTime();
        return (int) leases.values().stream().filter(lease -> lease.expiresAtNanos > now).count();
    }

    synchronized SearchSnapshotStore.Snapshot snapshot(String fingerprint) {
        return records.get(fingerprint);
    }


    private record Lease(String owner, long expiresAtNanos) { }
}
