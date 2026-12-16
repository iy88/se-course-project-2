package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public interface ActiveScopeReader {
    record ExpectedScope(UUID candidateId, long publicationEpoch) {
        public ExpectedScope {
            if (candidateId == null) {
                throw new IllegalArgumentException("A candidate ID is required for scope lookup");
            }
            if (publicationEpoch < 0) {
                throw new IllegalArgumentException("A publication epoch cannot be negative");
            }
        }
    }

    Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(PublicationPort.Kind kind,
            Collection<UUID> subjectIds);

    /**
     * Finds the newest verified attempt for the exact candidate identity that business currently
     * publishes. A verified but not-yet-published candidate must not hide the old formal scope.
     */
    default Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(PublicationPort.Kind kind,
            Map<UUID, ExpectedScope> expected) {
        Map<UUID, IndexExecutionStore.ActiveScope> latest = activeScopeDetails(kind, expected.keySet());
        Map<UUID, IndexExecutionStore.ActiveScope> matching = new HashMap<>();
        for (Map.Entry<UUID, IndexExecutionStore.ActiveScope> entry : latest.entrySet()) {
            ExpectedScope wanted = expected.get(entry.getKey());
            IndexExecutionStore.ActiveScope actual = entry.getValue();
            if (wanted != null && wanted.candidateId().equals(actual.candidateId())
                    && wanted.publicationEpoch() == actual.publicationEpoch()) {
                matching.put(entry.getKey(), actual);
            }
        }
        return matching;
    }
}
