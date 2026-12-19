package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface MaterialPorts {
    record DraftContext(UUID courseId, UUID contentId, long draftRevision) { }

    record LogicalFile(UUID materialId, UUID logicalFileId, String fileName, String mediaType) { }

    record ActiveMaterial(UUID materialId, UUID materialVersionId, long sourceRevision, long publicationEpoch,
            String fileSetFingerprint, String name) { }

    record Block(UUID blockId, UUID fileId, int ordinal, String unitRef, String text) { }

    record FrozenMaterial(ActiveMaterial source, long extractionAttempt, String contentHash, List<Block> blocks) { }

    record ConfirmedOriginal(ActiveMaterial source, UUID fileId, UUID logicalFileId, String mediaType) { }

    record FileInput(String fileName, String mediaType, long sizeBytes, String checksumAlgorithm, String checksum) { }

    record CreatedForDraft(UUID materialId, UUID versionId, UUID fileId, UUID uploadId, String fileName,
            String putUrl, Map<String, String> requiredHeaders, Instant expiresAt) { }

    record DraftMaterial(UUID materialId, String materialName, UUID logicalFileId, String fileName,
            String mediaType, UUID availableVersionId, Integer availableVersionNo, UUID targetVersionId,
            Integer targetVersionNo, String targetVersionStatus, UUID targetFileId,
            String targetFileUploadState, String targetFileExtractionState, boolean bindable,
            boolean maintainedByActor) { }

    record JointMaterialRef(UUID materialId, UUID materialVersionId, UUID materialFileId) { }

    record FrozenJointMaterial(UUID materialId, UUID materialVersionId, UUID materialFileId, int versionNo,
            String materialName, String fileName, String mediaType, long sizeBytes, String materialUploadState,
            String materialExtractionState) { }

    record JointMaterialState(UUID materialId, UUID materialVersionId, UUID materialFileId, int versionNo,
            String materialName, String fileName, String mediaType, long sizeBytes, String materialUploadState,
            String materialExtractionState, String materialVersionStatus, long sourceRevision,
            String indexInputDigest) { }

    enum JointActivationOutcome { READY, NOT_READY, INVALIDATED }

    record JointActivationCheck(JointActivationOutcome outcome, String failureCode,
            List<JointMaterialState> materials) { }

    // A material-only binding has no logicalFileId or displayMode; a file reference has both.
    record ActivationTarget(UUID materialId, UUID logicalFileId, CoursePorts.DisplayMode displayMode) { }

    record ActivationEvidence(ActivationTarget target, ActiveMaterial material, UUID fileId) { }

    interface CourseActivation {
        // Caller owns the transaction. Acquire material/version locks before any course/content
        // lock. Read current eligibility under those locks and hold them until caller completion.
        // Optional.empty means an ineligible target; an empty target list is valid and succeeds.
        Optional<List<ActivationEvidence>> lockAndValidate(List<ActivationTarget> targets);
    }

    LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId);

    default CreatedForDraft createForDraft(UUID actorId, boolean admin, String name, String versionNote,
            FileInput file, UUID requestId, Instant now) {
        throw new UnsupportedOperationException("Material draft creation is not available.");
    }

    default List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds) {
        throw new UnsupportedOperationException("Material draft inspection is not available.");
    }

    default FrozenJointMaterial freezeForJointReview(UUID actorId, boolean admin, UUID reviewRequestId,
            JointMaterialRef ref, Instant now) {
        throw new UnsupportedOperationException("Joint material freeze is not available.");
    }

    default List<JointMaterialState> inspectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs) {
        throw new UnsupportedOperationException("Joint material inspection is not available.");
    }

    default void approveJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, Instant now) {
        throw new UnsupportedOperationException("Joint material approval is not available.");
    }

    default void rejectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, String reason, Instant now) {
        throw new UnsupportedOperationException("Joint material rejection is not available.");
    }

    default void withdrawJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now) {
        throw new UnsupportedOperationException("Joint material withdrawal is not available.");
    }

    default JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<JointMaterialRef> refs, Instant now) {
        return lockJointMaterialsForActivation(reviewRequestId, refs, List.of(), now);
    }

    // Locks the joint candidates and every bound activation target material in one global-order
    // pass before any course lock is taken, including targets that do not join the review.
    default JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<JointMaterialRef> refs, List<ActivationTarget> activationTargets, Instant now) {
        throw new UnsupportedOperationException("Joint material activation check is not available.");
    }

    default String activateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, Instant now) {
        throw new UnsupportedOperationException("Joint material activation is not available.");
    }

    default void invalidateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now) {
        throw new UnsupportedOperationException("Joint material invalidation is not available.");
    }

    ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference);

    FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution);

    List<ActiveMaterial> activeProjection(List<UUID> materialIds);
}
