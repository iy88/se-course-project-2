package io.github.iy88.project2.material.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class MaterialJointReviewsTest {
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID FILE = UUID.randomUUID();
    private static final UUID OBJECT = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID REVIEWER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-11T04:00:00Z");
    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialReviewRepository reviews = mock(MaterialReviewRepository.class);
    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialExtractions extractionTasks = mock(MaterialExtractions.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private final PublicationPort publications = mock(PublicationPort.class);
    private final MaterialVersions materialVersions = mock(MaterialVersions.class);
    private final MaterialJointReviews service = new MaterialJointReviews(materials, versions, files, reviews,
            extractions, extractionTasks, objects, tasks, publications, materialVersions);

    private MaterialEntity material;
    private MaterialVersionEntity version;
    private MaterialFileEntity file;

    @BeforeEach
    void setUp() {
        material = new MaterialEntity(MATERIAL, "资料", ACTOR, NOW);
        version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "说明", ACTOR, NOW);
        file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf", "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        file.extraction(MaterialExtractionState.READY);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material));
        when(versions.find(VERSION, true)).thenReturn(Optional.of(version));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        when(versions.availableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of());
    }

    @Test
    void inspectDraftMaterialsReportsTargetAndBindableState() {
        MaterialVersionEntity available = new MaterialVersionEntity(UUID.randomUUID(), MATERIAL, 1, "v1", ACTOR, NOW);
        available.submit(MaterialExtractions.fingerprint(file), NOW);
        available.approve("hash");
        available.activate(NOW);
        version.submit(MaterialExtractions.fingerprint(file), NOW);
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(available));
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version, available));

        var rows = service.inspectDraftMaterials(ACTOR, false, List.of(MATERIAL));

        assertEquals(1, rows.size());
        var row = rows.getFirst();
        assertEquals(MATERIAL, row.materialId());
        assertEquals(version.id(), row.targetVersionId());
        assertEquals("PENDING_REVIEW", row.targetVersionStatus());
        assertEquals("CONFIRMED", row.targetFileUploadState());
        assertEquals("READY", row.targetFileExtractionState());
        assertTrue(row.bindable());
        assertTrue(row.maintainedByActor());
    }

    @Test
    void freezeForJointReviewTransitionsTheEditingVersion() {
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.empty());
        when(extractions.latest(VERSION)).thenReturn(Optional.empty());

        var frozen = service.freezeForJointReview(ACTOR, false, UUID.randomUUID(),
                new MaterialPorts.JointMaterialRef(MATERIAL, VERSION, FILE), NOW);

        assertEquals(MATERIAL, frozen.materialId());
        assertEquals(VERSION, frozen.materialVersionId());
        assertEquals(FILE, frozen.materialFileId());
        assertEquals(MaterialVersionStatus.PENDING_REVIEW, version.status());
        assertNotNull(version.jointReviewRequestId());
        assertEquals(MaterialExtractions.fingerprint(file), version.fileSetFingerprint());
        verify(extractionTasks).schedule(eq(version), eq(file), eq(version.fileSetFingerprint()), eq(NOW));
    }

    @Test
    void approveJointMaterialsRequiresReadyExtractionAndWritesTheIndexIntent() {
        String fingerprint = MaterialExtractions.fingerprint(file);
        UUID requestId = UUID.randomUUID();
        version.submitForJoint(fingerprint, requestId, NOW);
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 0, NOW);
        ready.ready(1, 10, "hash", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(ready));
        var refs = List.of(new MaterialPorts.JointMaterialRef(MATERIAL, VERSION, FILE));

        service.approveJointMaterials(requestId, refs, REVIEWER, "ADMIN", NOW);

        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, version.status());
        assertEquals("hash", version.indexInputDigest());
        assertEquals(requestId, version.jointReviewRequestId());
        verify(reviews).persist(any(MaterialReviewEntity.class));
        verify(tasks).indexWrite(any(PublicationPort.Intent.class), eq(NOW));

        MaterialVersionEntity second = new MaterialVersionEntity(UUID.randomUUID(), MATERIAL, 2, "说明", ACTOR, NOW);
        second.submitForJoint(fingerprint, requestId, NOW);
        when(versions.find(second.id(), true)).thenReturn(Optional.of(second));
        when(files.active(second.id(), false)).thenReturn(Optional.of(file));
        when(extractions.latest(second.id())).thenReturn(Optional.empty());
        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> service.approveJointMaterials(requestId,
                List.of(new MaterialPorts.JointMaterialRef(MATERIAL, second.id(), FILE)), REVIEWER, "ADMIN", NOW));
        assertEquals("EXTRACTION_NOT_READY", failure.code());
        verify(versions, never()).flush();
    }

    @Test
    void rejectAndWithdrawReleaseReservedCandidates() {
        UUID requestId = UUID.randomUUID();
        String fingerprint = MaterialExtractions.fingerprint(file);
        version.submitForJoint(fingerprint, requestId, NOW);
        var refs = List.of(new MaterialPorts.JointMaterialRef(MATERIAL, VERSION, FILE));

        service.rejectJointMaterials(requestId, refs, REVIEWER, "ADMIN", "请补充说明", NOW);
        assertEquals(MaterialVersionStatus.REJECTED, version.status());
        assertNull(version.jointReviewRequestId());

        MaterialVersionEntity next = new MaterialVersionEntity(UUID.randomUUID(), MATERIAL, 2, "说明", ACTOR, NOW);
        next.submitForJoint(fingerprint, requestId, NOW);
        when(versions.find(next.id(), true)).thenReturn(Optional.of(next));
        when(files.active(next.id(), false)).thenReturn(Optional.of(file));
        service.withdrawJointMaterials(requestId,
                List.of(new MaterialPorts.JointMaterialRef(MATERIAL, next.id(), FILE)), "撤回", NOW);
        assertEquals(MaterialVersionStatus.WITHDRAWN, next.status());
        assertNull(next.jointReviewRequestId());
    }

    @Test
    void activationSwitchesPointersOnlyAfterTheCheckIsReady() {
        String fingerprint = MaterialExtractions.fingerprint(file);
        UUID requestId = UUID.randomUUID();
        version.submitForJoint(fingerprint, requestId, NOW);
        version.approve("hash");
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 0, NOW);
        ready.ready(1, 10, "hash", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(ready));
        var refs = List.of(new MaterialPorts.JointMaterialRef(MATERIAL, VERSION, FILE));

        var check = service.lockJointMaterialsForActivation(requestId, refs, NOW);
        assertEquals(MaterialPorts.JointActivationOutcome.READY, check.outcome());
        String failure = service.activateJointMaterials(requestId, refs, NOW);

        assertNull(failure);
        assertEquals(MaterialVersionStatus.AVAILABLE, version.status());
        assertNull(version.jointReviewRequestId());
        assertEquals(1, material.sourceRevision());
        verify(publications).visibilityChanged();
        verify(versions).flush();
    }

    @Test
    void activationLocksBoundMaterialsAndRequiredVersionsInOneSortedPass() {
        UUID boundMaterialId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID jointMaterialId = UUID.fromString("00000000-0000-4000-8000-000000000002");
        UUID jointVersionId = UUID.fromString("00000000-0000-4000-8000-000000000003");
        UUID boundAvailableId = UUID.fromString("00000000-0000-4000-8000-000000000004");
        UUID jointAvailableId = UUID.fromString("00000000-0000-4000-8000-000000000005");
        MaterialEntity boundMaterial = new MaterialEntity(boundMaterialId, "已上线资料", ACTOR, NOW);
        MaterialEntity jointMaterial = new MaterialEntity(jointMaterialId, "联合资料", ACTOR, NOW);
        MaterialVersionEntity jointVersion = new MaterialVersionEntity(jointVersionId, jointMaterialId, 1, "说明",
                ACTOR, NOW);
        String fingerprint = MaterialExtractions.fingerprint(file);
        UUID requestId = UUID.randomUUID();
        jointVersion.submitForJoint(fingerprint, requestId, NOW);
        jointVersion.approve("hash");
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), jointVersionId,
                jointMaterialId, fingerprint, 0, NOW);
        ready.ready(1, 10, "hash", NOW);
        MaterialVersionEntity boundAvailable = new MaterialVersionEntity(boundAvailableId, boundMaterialId, 1,
                "说明", ACTOR, NOW);
        boundAvailable.submit(fingerprint, NOW);
        boundAvailable.approve("hash-bound");
        boundAvailable.activate(NOW);
        MaterialVersionEntity jointAvailable = new MaterialVersionEntity(jointAvailableId, jointMaterialId, 1,
                "说明", ACTOR, NOW);
        jointAvailable.submit(fingerprint, NOW);
        jointAvailable.approve("hash-joint");
        jointAvailable.activate(NOW);
        when(materials.lockByIds(List.of(boundMaterialId, jointMaterialId)))
                .thenReturn(List.of(boundMaterial, jointMaterial));
        when(versions.availableByMaterialIds(List.of(boundMaterialId, jointMaterialId)))
                .thenReturn(List.of(jointAvailable, boundAvailable));
        when(versions.find(jointVersionId, true)).thenReturn(Optional.of(jointVersion));
        when(versions.find(boundAvailableId, true)).thenReturn(Optional.of(boundAvailable));
        when(versions.find(jointAvailableId, true)).thenReturn(Optional.of(jointAvailable));
        when(files.active(jointVersionId, false)).thenReturn(Optional.of(file));
        when(extractions.latest(jointVersionId)).thenReturn(Optional.of(ready));

        var check = service.lockJointMaterialsForActivation(requestId,
                List.of(new MaterialPorts.JointMaterialRef(jointMaterialId, jointVersionId, FILE)),
                List.of(new MaterialPorts.ActivationTarget(boundMaterialId, null, null)), NOW);

        assertEquals(MaterialPorts.JointActivationOutcome.READY, check.outcome());
        InOrder order = inOrder(materials, versions);
        order.verify(materials).lockByIds(List.of(boundMaterialId, jointMaterialId));
        order.verify(versions).availableByMaterialIds(List.of(boundMaterialId, jointMaterialId));
        order.verify(versions).find(jointVersionId, true);
        order.verify(versions).find(boundAvailableId, true);
        order.verify(versions).find(jointAvailableId, true);
    }

    @Test
    void invalidationCleansVerifiedMaterialScope() {
        String fingerprint = MaterialExtractions.fingerprint(file);
        UUID requestId = UUID.randomUUID();
        version.submitForJoint(fingerprint, requestId, NOW);
        version.approve("hash");
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, "hash");
        when(publications.lockLatestReceipt(candidate)).thenReturn(Optional.of(new PublicationPort.Receipt(
                new PublicationPort.ExecutionKey(candidate, 1), PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "material-scope", 1, 1, "digest"), null)));
        var refs = List.of(new MaterialPorts.JointMaterialRef(MATERIAL, VERSION, FILE));

        service.invalidateJointMaterials(requestId, refs, "PUBLICATION_INVALIDATED", NOW);

        assertEquals(MaterialVersionStatus.PUBLICATION_INVALIDATED, version.status());
        assertNull(version.jointReviewRequestId());
        verify(tasks).indexCleanup(any(PublicationPort.RetiredScope.class), eq(NOW));
    }
}
