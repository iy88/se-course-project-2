package io.github.iy88.project2.material.kernel;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Response projections of the material HTTP contract. Records serialize with these names. */
public final class MaterialViews {
    private MaterialViews() { }

    public record AccountSummary(UUID accountId, String displayName) { }

    public record UploadTicket(UUID fileId, String fileName, UUID uploadId, String putUrl,
            java.util.Map<String, String> requiredHeaders, Instant expiresAt) { }

    public record Created(UUID materialId, UUID versionId, UploadTicket upload) { }

    public record File(UUID fileId, String fileName, String mediaType, long sizeBytes,
            MaterialUploadState uploadState, MaterialExtractionState extractionState) { }

    public record SubmitBlocker(String code, UUID fileId) { }

    public record Version(UUID versionId, UUID materialId, int versionNo, MaterialVersionStatus status,
            String versionNote, String fileSetFingerprint, File file, boolean canSubmit,
            List<SubmitBlocker> submitBlockers) { }

    public record VersionCreated(UUID versionId, UUID materialId, int versionNo, MaterialVersionStatus status,
            String versionNote, String fileSetFingerprint, File file, boolean canSubmit,
            List<SubmitBlocker> submitBlockers, UploadTicket upload) { }

    public record Review(String decision, String reason, AccountSummary reviewer, Instant decidedAt) { }

    public record ManagementVersion(UUID versionId, int versionNo, MaterialVersionStatus status, String versionNote,
            Instant submittedAt, Instant effectiveAt, String fileSetFingerprint, Review review, File file) { }

    public record OpenTakedown(UUID requestId, MaterialTakedownStatus status, Instant submittedAt,
            UUID targetVersionId) { }

    public record Management(UUID materialId, String name, AccountSummary maintainer, boolean restrictNewBinding,
            UUID currentAvailableVersionId, List<ManagementVersion> versions, OpenTakedown openTakedownRequest) { }

    public record Maintainer(UUID materialId, AccountSummary maintainer) { }

    public record Takedown(UUID requestId, UUID materialId, UUID targetVersionId, MaterialTakedownStatus status,
            String reason, UUID impactConfirmedVersionId, Instant impactConfirmedAt, AccountSummary reviewer,
            String decisionReason, UUID decidedVersionId, UUID autoWithdrawnVersionId, Instant decidedAt) { }

    public enum TakedownTargetType { COURSE, SECTION }

    public record TakedownBinding(TakedownTargetType targetType, UUID targetId) { }

    public record PublishedCourse(UUID courseId, String courseName, UUID publishedContentId,
            List<TakedownBinding> bindings) { }

    public record DraftCourse(UUID courseId, String courseName, long draftRevision, List<TakedownBinding> bindings) { }

    public record TakedownImpact(String fingerprint, UUID targetVersionId, int targetVersionNo,
            List<PublishedCourse> publishedCourses, List<DraftCourse> draftOnlyCourses, Instant computedAt) { }

    public record TakedownAccepted(Takedown request, TakedownImpact impact) { }

    public record AffectedCourse(UUID courseId, String courseName) { }

    public record TakedownDecided(UUID requestId, UUID materialId, UUID targetVersionId,
            MaterialTakedownStatus status, String reason, UUID impactConfirmedVersionId, Instant impactConfirmedAt,
            AccountSummary reviewer, String decisionReason, UUID decidedVersionId, UUID autoWithdrawnVersionId,
            Instant decidedAt, List<AffectedCourse> affectedCourses) { }

    public record ConfirmedUpload(UUID fileId, UUID objectId, String uploadState, String extractionState) { }

    public record Restriction(UUID materialId, boolean restrictNewBinding) { }

    public record WorkbenchRow(UUID materialId, String name, UUID versionId, MaterialVersionStatus versionStatus,
            UUID activeVersionId, Integer activeVersionNo, Instant updatedAt) { }

    public record WorkbenchPage(List<WorkbenchRow> items, long total, int page, int size) { }

    public record PickerRow(UUID materialId, UUID logicalFileId, String fileName, String mediaType) { }

    public record PickerPage(List<PickerRow> items, long total, int page, int size) { }

    public record PublicationRetry(UUID candidateId, long publicationEpoch, long attempt) { }

    public record ExtractionImageRef(UUID fileId, String unitRef, String kind, String relationType) { }

    public record ExtractionBlock(UUID blockId, UUID fileId, UUID objectId, String fileName, int ordinal,
            String unitType, String unitRef, String text, List<ExtractionImageRef> imageRefs) { }

    public record Extraction(UUID versionId, MaterialExtractionState status, String fileSetFingerprint, int attempt,
            String extractorName, String extractorVersion, int blockCount, int charCount,
            List<ExtractionBlock> blocks, List<String> warnings) { }
}
