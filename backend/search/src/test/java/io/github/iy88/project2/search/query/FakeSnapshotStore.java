package io.github.iy88.project2.search.query;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Process-local store double that mirrors the shared contract: one immutable record per
 * fingerprint scope, replaced only by a winning index version.
 */
final class FakeSnapshotStore implements SearchSnapshotStore {
    private final Map<String, SearchSnapshotStore.Snapshot> records = new HashMap<>();
    Runnable onHit = () -> { };
    int renewals;
    private boolean fail;

    @Override
    public Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation) {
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
    public SearchSnapshotStore.Snapshot publish(String fingerprint, SearchSnapshotStore.Snapshot candidate) {
        checkAvailable();
        SearchSnapshotStore.Snapshot bounded = bounded(candidate);
        SearchSnapshotStore.Snapshot current = records.get(fingerprint);
        if (current != null && !wins(bounded, current)) {
            return current;
        }
        records.put(fingerprint, bounded);
        return bounded;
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

    void expireAll() {
        records.clear();
    }

    List<SearchCandidate> cached() {
        return records.values().stream().flatMap(snapshot -> snapshot.items().stream()).toList();
    }

    int records() {
        return records.size();
    }
}
