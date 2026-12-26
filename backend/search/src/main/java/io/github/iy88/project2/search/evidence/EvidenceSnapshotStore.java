package io.github.iy88.project2.search.evidence;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads exact material evidence from the PostgreSQL vector snapshot under the active scope. */
public interface EvidenceSnapshotStore {
    Optional<EvidenceSearchPort.SectionPassage> findSectionSnapshot(EvidenceSearchPort.SectionRef ref);

    Optional<Row> findMaterialSnapshot(UUID materialId, UUID materialVersionId, long publicationEpoch,
            String modelGeneration, String chunkKey);

    record Row(UUID materialId, UUID materialVersionId, UUID materialFileId, long sourceRevision,
            String chunkKey, String title, String text, EvidenceSearchPort.Locator locator,
            List<EvidenceSearchPort.MediaRef> mediaRefs) {
        public Row {
            if (materialId == null || materialVersionId == null) {
                throw new IllegalArgumentException("A snapshot row requires its material version");
            }
            if (chunkKey == null || chunkKey.isBlank()) {
                throw new IllegalArgumentException("A snapshot row requires its chunk key");
            }
            if (locator == null || text == null) {
                throw new IllegalArgumentException("A snapshot row requires its locator and text");
            }
            mediaRefs = mediaRefs == null ? List.of() : List.copyOf(mediaRefs);
            title = title == null ? "" : title;
        }
    }
}
