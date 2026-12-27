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
            String fileSetFingerprint, String name, String mediaType) {
        public ActiveMaterial(UUID materialId, UUID materialVersionId, long sourceRevision,
                long publicationEpoch, String fileSetFingerprint, String name) {
            this(materialId, materialVersionId, sourceRevision, publicationEpoch, fileSetFingerprint, name, null);
        }
    }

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

        /** Same checks and lifetime for read-only evidence. Writers must still use lockAndValidate. */
        default Optional<List<ActivationEvidence>> lockForEvidence(List<ActivationTarget> targets) {
            return lockAndValidate(targets);
        }
    }

    LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId);

    CreatedForDraft createForDraft(UUID actorId, boolean admin, String name, String versionNote,
            FileInput file, UUID requestId, Instant now);

    List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds);

    FrozenJointMaterial freezeForJointReview(UUID actorId, boolean admin, UUID reviewRequestId,
            JointMaterialRef ref, Instant now);

    List<JointMaterialState> inspectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs);

    void approveJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, Instant now);

    void rejectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, String reason, Instant now);

    void withdrawJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now);

    // Locks the joint candidates and every bound activation target material in one global-order
    // pass before any course lock is taken, including targets that do not join the review.
    JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<JointMaterialRef> refs, List<ActivationTarget> activationTargets, Instant now);

    String activateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, Instant now);

    void invalidateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now);

    ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference);

    FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution);

    List<ActiveMaterial> activeProjection(List<UUID> materialIds);
}
