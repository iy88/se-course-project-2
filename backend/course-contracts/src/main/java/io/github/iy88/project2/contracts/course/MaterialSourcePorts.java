package io.github.iy88.project2.contracts.course;

import io.github.iy88.project2.core.security.access.AccessLevel;
import java.io.IOException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Read and open contracts for exact material versions used by QA citations and evidence. */
public interface MaterialSourcePorts {
    record Openable(boolean openable, String reasonCode) { }

    record CitationSource(UUID materialId, UUID versionId, UUID fileId) { }

    enum CitationAvailability { AVAILABLE, UNAVAILABLE, UNKNOWN }

    record VersionSnapshot(UUID materialId, UUID materialVersionId, UUID fileId, String fileName,
            String mediaType, UUID objectId, String materialName, String versionNote, Instant effectiveAt,
            String versionStatus, String fileSetFingerprint, long extractionAttempt, String contentHash,
            boolean publiclyBound) { }

    record ImageRef(UUID imageId, UUID objectId, String kind, String unitType, String unitRef,
            int imageOrdinal, String mediaType, String relationType, int relationOrdinal, String checksum) { }

    record Block(UUID blockId, UUID fileId, UUID objectId, String fileName, int ordinal, String unitType,
            String unitRef, String text, List<ImageRef> imageRefs) {
        public Block {
            imageRefs = imageRefs == null ? List.of() : List.copyOf(imageRefs);
        }
    }

    record FrozenBlocks(UUID materialId, UUID materialVersionId, UUID fileId, UUID objectId,
            String fileName, String mediaType, String materialName, String versionNote, Instant effectiveAt,
            String versionStatus, String fileSetFingerprint, long extractionAttempt, String contentHash,
            List<Block> blocks) {
        public FrozenBlocks {
            blocks = blocks == null ? List.of() : List.copyOf(blocks);
        }
    }

    record EvidenceImage(UUID imageId, UUID objectId, UUID materialId, UUID materialVersionId,
            UUID materialFileId, String unitType, String unitRef, int imageOrdinal, String mediaType,
            String locator, String checksum, long sizeBytes) { }

    record OpenResult(String redirectUrl, String failureCode, boolean unavailable) {
        public static OpenResult opened(String redirectUrl) {
            return new OpenResult(redirectUrl, null, false);
        }

        public static OpenResult unavailable(String failureCode) {
            return new OpenResult(null, failureCode, true);
        }

        public static OpenResult sourceUnavailable() {
            return new OpenResult(null, "SOURCE_UNAVAILABLE", false);
        }
    }

    /** Returns only the current AVAILABLE version with a valid public binding. */
    FrozenBlocks readActiveBlocks(UUID materialVersionId);

    Optional<VersionSnapshot> findVersionSnapshot(UUID materialVersionId);

    Openable isOpenable(UUID materialVersionId);

    /** One result per requested version, including missing or no longer published sources. */
    Map<UUID, Openable> openability(Collection<UUID> versionIds);

    /** Projects current exact-file availability without signing a URL or recording a visit. */
    Map<CitationSource, CitationAvailability> citationAvailability(Collection<CitationSource> sources);

    /** Returns the stored names of the requested exact, currently available citation files. */
    Map<CitationSource, String> citationFileNames(Collection<CitationSource> sources);

    List<EvidenceImage> evidenceImages(UUID materialVersionId, UUID materialFileId, String unitRef);

    Optional<byte[]> readImage(UUID materialVersionId, UUID materialFileId, UUID objectId, long sizeBytes)
            throws IOException;

    /** Hold shared locks on historical and current parents together, then historical versions, until commit. */
    void lockSources(List<UUID> materialVersionIds, List<UUID> currentMaterialIds);

    /** Authorizes an exact historical citation and records one MATERIAL visit fact on success. */
    OpenResult openCitation(UUID actorId, AccessLevel accessLevel, UUID materialId, UUID materialVersionId,
            UUID materialFileId, UUID courseId, UUID sectionId, UUID visitId, Instant now);
}
