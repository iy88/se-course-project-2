package io.github.iy88.project2.search.evidence;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Reads exact material evidence from the PostgreSQL vector snapshot under the active scope. */
public interface EvidenceSnapshotStore {
    Optional<EvidenceSearchPort.SectionPassage> findSectionSnapshot(EvidenceSearchPort.SectionRef ref);

    Optional<Row> findMaterialSnapshot(UUID materialId, UUID materialVersionId, long publicationEpoch,
            String modelGeneration, String chunkKey);

    record Key(UUID subjectId, UUID candidateId, long publicationEpoch, String modelGeneration, String chunkKey) {
        public static Key section(EvidenceSearchPort.SectionRef ref) {
            return new Key(ref.courseId(), ref.contentId(), ref.publicationEpoch(), ref.modelGeneration(), ref.chunkKey());
        }
    }

    default Map<Key, Row> materialSnapshots(List<Key> keys) {
        Map<Key, Row> rows = new HashMap<>();
        for (Key key : keys.stream().distinct().toList()) {
            findMaterialSnapshot(key.subjectId(), key.candidateId(), key.publicationEpoch(),
                    key.modelGeneration(), key.chunkKey()).ifPresent(row -> rows.put(key, row));
        }
        return rows;
    }

    default Map<EvidenceSearchPort.SectionRef, EvidenceSearchPort.SectionPassage> sectionSnapshots(
            List<EvidenceSearchPort.SectionRef> refs) {
        Map<EvidenceSearchPort.SectionRef, EvidenceSearchPort.SectionPassage> rows = new HashMap<>();
        for (var ref : refs.stream().distinct().toList()) {
            findSectionSnapshot(ref).ifPresent(row -> rows.put(ref, row));
        }
        return rows;
    }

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
