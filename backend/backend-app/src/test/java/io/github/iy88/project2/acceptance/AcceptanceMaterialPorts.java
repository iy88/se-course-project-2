package io.github.iy88.project2.acceptance;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Search integration fixture exposing the frozen extraction and active versions. */
public final class AcceptanceMaterialPorts {
    private AcceptanceMaterialPorts() { }

    public static MaterialPorts create(AcceptanceFixtureStore store) {
        MaterialPorts port = mock(MaterialPorts.class);
        when(port.frozenForIndex(any())).thenAnswer(call -> frozenForIndex(store, call.getArgument(0)));
        when(port.activeProjection(anyList())).thenAnswer(call -> activeProjection(store, call.getArgument(0)));
        return port;
    }

    private static MaterialPorts.FrozenMaterial frozenForIndex(AcceptanceFixtureStore store,
            PublicationPort.ExecutionKey execution) {
        var candidate = execution.candidate();
        var material = store.materialVersion(candidate.candidateId());
        var blocks = store.blocks(material.versionId()).stream()
                .map(block -> new MaterialPorts.Block(block.blockId(), block.fileId(), block.ordinal(), block.unitRef(),
                        block.text())).toList();
        return new MaterialPorts.FrozenMaterial(new MaterialPorts.ActiveMaterial(material.materialId(), material.versionId(),
                material.sourceRevision(), material.publicationEpoch(), material.fileSetFingerprint(),
                material.name()), 1, store.materialHash(material.versionId()), blocks);
    }

    private static List<MaterialPorts.ActiveMaterial> activeProjection(AcceptanceFixtureStore store,
            List<UUID> materialIds) {
        List<MaterialPorts.ActiveMaterial> result = new ArrayList<>();
        for (var material : store.activeMaterials()) {
            if (materialIds.isEmpty() || materialIds.contains(material.materialId())) {
                result.add(new MaterialPorts.ActiveMaterial(material.materialId(), material.versionId(),
                        material.sourceRevision(), material.publicationEpoch(), material.fileSetFingerprint(),
                        material.name()));
            }
        }
        return result;
    }
}
