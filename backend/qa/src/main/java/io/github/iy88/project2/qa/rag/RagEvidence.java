package io.github.iy88.project2.qa.rag;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import java.util.List;
import java.util.UUID;

/** Selected evidence that will actually be sent in this model request. */
public record RagEvidence(String evidenceId, UUID materialId, UUID materialVersionId,
        UUID materialFileId, String chunkKey, String scopeKey, String modelGeneration,
        long publicationEpoch, long sourceRevision, QaPorts.Locator locator, String text,
        List<EvidenceSearchPort.MediaRef> mediaRefs, int rank, String title,
        List<EvidenceSource> sources) {
    public RagEvidence {
        requireText(evidenceId, "An evidence ID is required");
        if (materialId == null || materialVersionId == null) {
            throw new IllegalArgumentException("Evidence requires its material version identity");
        }
        requireIdentity(chunkKey, scopeKey);
        requireText(modelGeneration, "Evidence requires its model generation");
        if (locator == null || text == null) {
            throw new IllegalArgumentException("Evidence requires its locator and text");
        }
        if (rank < 1) {
            throw new IllegalArgumentException("Evidence rank starts at one");
        }
        mediaRefs = mediaRefs == null ? List.of() : List.copyOf(mediaRefs);
        title = title == null ? "" : title;
        if (sources == null) {
            sources = List.of();
        } else {
            if (sources.stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalArgumentException("Evidence sources must not contain null entries");
            }
            sources = List.copyOf(sources);
        }
    }

    public RagEvidence(String evidenceId, UUID materialId, UUID materialVersionId,
            UUID materialFileId, String chunkKey, String scopeKey, String modelGeneration,
            long publicationEpoch, long sourceRevision, QaPorts.Locator locator, String text,
            List<EvidenceSearchPort.MediaRef> mediaRefs, int rank, String title) {
        this(evidenceId, materialId, materialVersionId, materialFileId, chunkKey, scopeKey,
                modelGeneration, publicationEpoch, sourceRevision, locator, text, mediaRefs, rank,
                title, List.of());
    }

    public RagEvidence withSources(List<EvidenceSource> nextSources) {
        return new RagEvidence(evidenceId, materialId, materialVersionId, materialFileId, chunkKey,
                scopeKey, modelGeneration, publicationEpoch, sourceRevision, locator, text,
                mediaRefs, rank, title, nextSources);
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireIdentity(String chunkKey, String scopeKey) {
        if (chunkKey == null || chunkKey.isBlank() || scopeKey == null || scopeKey.isBlank()) {
            throw new IllegalArgumentException("Evidence requires its chunk and scope identity");
        }
    }
}
