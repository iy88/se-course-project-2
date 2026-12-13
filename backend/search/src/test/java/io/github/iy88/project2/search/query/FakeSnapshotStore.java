package io.github.iy88.project2.search.query;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Process-local store double that mirrors the shared contract: one latest pointer per fingerprint
 * scope plus one immutable record per search id. Superseded records remain readable until expiry.
 */
final class FakeSnapshotStore implements SearchSnapshotStore {
    private static final int MAX_ITEMS = 100;
    private final Map<String, Map<UUID, SearchSnapshotStore.Snapshot>> records = new HashMap<>();
    private final Map<String, UUID> latest = new HashMap<>();
    private final Map<String, Integer> invalidations = new HashMap<>();
    private boolean fail;

    @Override
    public Optional<SearchSnapshotStore.Snapshot> find(String fingerprint) {
        checkAvailable();
        UUID searchId = latest.get(fingerprint);
        if (searchId == null) {
            return Optional.empty();
        }
        Map<UUID, SearchSnapshotStore.Snapshot> scope = records.get(fingerprint);
        return Optional.ofNullable(scope == null ? null : scope.get(searchId));
    }

    @Override
    public Optional<SearchSnapshotStore.Snapshot> findById(String fingerprint, UUID searchId) {
        checkAvailable();
        Map<UUID, SearchSnapshotStore.Snapshot> scope = records.get(fingerprint);
        return Optional.ofNullable(scope == null ? null : scope.get(searchId));
    }

    @Override
    public SearchSnapshotStore.Snapshot publish(String fingerprint, SearchSnapshotStore.Snapshot candidate) {
        checkAvailable();
        SearchSnapshotStore.Snapshot bounded = bounded(candidate);
        Map<UUID, SearchSnapshotStore.Snapshot> scope = records.computeIfAbsent(fingerprint,
                ignored -> new HashMap<>());
        SearchSnapshotStore.Snapshot current = find(fingerprint).orElse(null);
        if (current != null) {
            if (!wins(bounded, current)) {
                return current;
            }
            scope.put(bounded.searchId(), bounded);
            latest.put(fingerprint, bounded.searchId());
            return bounded;
        }
        SearchSnapshotStore.Snapshot existing = scope.get(bounded.searchId());
        if (existing != null && !wins(bounded, existing)) {
            latest.put(fingerprint, existing.searchId());
            return existing;
        }
        scope.put(bounded.searchId(), bounded);
        latest.put(fingerprint, bounded.searchId());
        return bounded;
    }

    private static boolean wins(SearchSnapshotStore.Snapshot candidate, SearchSnapshotStore.Snapshot current) {
        return candidate.revision() > current.revision()
                || (candidate.revision() == current.revision()
                        && !candidate.generation().equals(current.generation()));
    }

    @Override
    public void invalidate(String fingerprint, UUID searchId) {
        checkAvailable();
        Map<UUID, SearchSnapshotStore.Snapshot> scope = records.get(fingerprint);
        if (scope != null) {
            scope.remove(searchId);
            if (scope.isEmpty()) {
                records.remove(fingerprint);
            }
        }
        if (searchId.equals(latest.get(fingerprint))) {
            latest.remove(fingerprint);
        }
        invalidations.merge(fingerprint, 1, Integer::sum);
    }

    private void checkAvailable() {
        if (fail) {
            throw new SearchExceptions.SearchUnavailable();
        }
    }

    private static SearchSnapshotStore.Snapshot bounded(SearchSnapshotStore.Snapshot candidate) {
        if (candidate.items().size() <= MAX_ITEMS) {
            return candidate;
        }
        return new SearchSnapshotStore.Snapshot(candidate.searchId(),
                List.copyOf(candidate.items().subList(0, MAX_ITEMS)), candidate.revision(), candidate.generation());
    }

    void fail() {
        fail = true;
    }

    void expireAll() {
        records.clear();
        latest.clear();
    }

    List<SearchCandidate> cached() {
        return records.values().stream().flatMap(scope -> scope.values().stream())
                .flatMap(snapshot -> snapshot.items().stream()).toList();
    }

    int invalidations() {
        return invalidations.values().stream().mapToInt(Integer::intValue).sum();
    }
}
