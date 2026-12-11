package io.github.iy88.project2.contracts.course;

import java.util.List;
import java.util.UUID;

public interface MaterialPorts {
    record DraftContext(UUID courseId, UUID contentId, long draftRevision) { }

    record LogicalFile(UUID materialId, UUID logicalFileId, String fileName, String mediaType) { }

    record ActiveMaterial(UUID materialId, UUID materialVersionId, long sourceRevision, long publicationEpoch,
            String fileSetFingerprint, String name) { }

    record Block(UUID blockId, UUID fileId, int ordinal, String unitRef, String text) { }

    record FrozenMaterial(ActiveMaterial source, long extractionAttempt, String contentHash, List<Block> blocks) { }

    record ConfirmedOriginal(ActiveMaterial source, UUID fileId, UUID logicalFileId, String mediaType) { }

    LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId);

    ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference);

    FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution);

    List<ActiveMaterial> activeProjection(List<UUID> materialIds);
}
