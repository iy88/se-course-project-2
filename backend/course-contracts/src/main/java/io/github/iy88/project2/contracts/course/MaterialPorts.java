package io.github.iy88.project2.contracts.course;

import java.util.List;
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

    // A material-only binding has no logicalFileId or displayMode; a file reference has both.
    record ActivationTarget(UUID materialId, UUID logicalFileId, CoursePorts.DisplayMode displayMode) { }

    record ActivationEvidence(ActivationTarget target, ActiveMaterial material, UUID fileId) { }

    interface CourseActivation {
        // Caller owns the transaction. Acquire material/version locks before any course/content
        // lock. Read current eligibility under those locks and hold them until caller completion.
        // Optional.empty means an ineligible target; an empty target list is valid and succeeds.
        Optional<List<ActivationEvidence>> lockAndValidate(List<ActivationTarget> targets);

        // True only when every ineligible target can still become eligible through material
        // publication. Callers use this to defer rather than permanently invalidate a candidate.
        default boolean hasPendingActivation(List<ActivationTarget> targets) {
            return false;
        }
    }

    LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId);

    ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference);

    FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution);

    List<ActiveMaterial> activeProjection(List<UUID> materialIds);
}
