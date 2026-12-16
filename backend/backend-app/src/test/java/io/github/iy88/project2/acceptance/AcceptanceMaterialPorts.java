package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// TODO(#79): Remove this temporary adapter when the material slice supplies its production
// MaterialPorts implementation and can expose the same frozen extraction to integration tests.
/** Test-only MaterialPorts backed by one explicit extraction fixture per document. */
public final class AcceptanceMaterialPorts implements MaterialPorts {
    private final AcceptanceFixtureStore store;

    public AcceptanceMaterialPorts(AcceptanceFixtureStore store) {
        this.store = store;
    }

    @Override
    public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
        var candidate = execution.candidate();
        var material = store.materialVersion(candidate.candidateId());
        var blocks = store.blocks(material.versionId()).stream()
                .map(block -> new Block(block.blockId(), block.fileId(), block.ordinal(), block.unitRef(),
                        block.text())).toList();
        return new FrozenMaterial(new ActiveMaterial(material.materialId(), material.versionId(),
                material.sourceRevision(), material.publicationEpoch(), material.fileSetFingerprint(),
                material.name()), 1, store.materialHash(material.versionId()), blocks);
    }

    @Override
    public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
        List<ActiveMaterial> result = new ArrayList<>();
        for (var material : store.activeMaterials()) {
            if (materialIds.isEmpty() || materialIds.contains(material.materialId())) {
                result.add(new ActiveMaterial(material.materialId(), material.versionId(),
                        material.sourceRevision(), material.publicationEpoch(), material.fileSetFingerprint(),
                        material.name()));
            }
        }
        return result;
    }

    @Override
    public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
        throw new UnsupportedOperationException("Acceptance fixture has no upload workflow");
    }

    @Override
    public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference) {
        throw new UnsupportedOperationException("Acceptance fixture has no signed open workflow");
    }
}
