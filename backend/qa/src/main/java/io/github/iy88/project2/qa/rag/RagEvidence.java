package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import java.util.List;
import java.util.UUID;

/** Selected evidence that will actually be sent in this model request. */
public record RagEvidence(String evidenceId, UUID materialId, UUID materialVersionId,
        UUID materialFileId, String chunkKey, String scopeKey, String modelGeneration,
        long publicationEpoch, long sourceRevision, QaPorts.Locator locator, String text,
        List<EvidenceSearchPort.MediaRef> mediaRefs, int rank, String title) {
    public RagEvidence {
        if (evidenceId == null || evidenceId.isBlank()) {
            throw new IllegalArgumentException("An evidence ID is required");
        }
        if (materialId == null || materialVersionId == null) {
            throw new IllegalArgumentException("Evidence requires its material version identity");
        }
        if (chunkKey == null || chunkKey.isBlank() || scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("Evidence requires its chunk and scope identity");
        }
        if (modelGeneration == null || modelGeneration.isBlank()) {
            throw new IllegalArgumentException("Evidence requires its model generation");
        }
        if (locator == null || text == null) {
            throw new IllegalArgumentException("Evidence requires its locator and text");
        }
        if (rank < 1) {
            throw new IllegalArgumentException("Evidence rank starts at one");
        }
        mediaRefs = mediaRefs == null ? List.of() : List.copyOf(mediaRefs);
        title = title == null ? "" : title;
    }
}
