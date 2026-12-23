package io.github.iy88.project2.contracts.semantic;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Exact, verified search snapshots, retained according to search's own lifecycle. */
public interface SemanticSourcePort {
    String currentGeneration();

    /**
     * Returns empty when the course has no current published content.
     * @throws SourceManifestUnavailable when the generation or the published course's verified snapshot is not ready
     */
    Optional<SourceManifestRef> freezePublishedVectorManifest(UUID courseId, String modelGeneration);

    SourcePage readFrozenVectorPage(SourceManifestRef ref, String cursor, int limit);

    record SourceManifestRef(UUID courseId, UUID contentId, long publicationEpoch, String modelGeneration,
            String manifestId, String manifestDigest, int expectedChunkCount, int dimensions) { }

    record SourcePage(SourceManifestRef manifestRef, List<SourceChunk> chunks, String nextCursor, boolean complete) { }

    record SourceChunk(String chunkKey, String kind, Locator locator, String vectorDigest, List<Float> embedding) { }

    record Locator(UUID chapterId, UUID sectionId) { }

    final class SourceManifestUnavailable extends RuntimeException {
        public SourceManifestUnavailable() {
            super("SOURCE_MANIFEST_UNAVAILABLE");
        }
    }
}
