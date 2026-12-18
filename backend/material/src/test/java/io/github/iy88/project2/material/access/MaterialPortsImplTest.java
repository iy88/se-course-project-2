package io.github.iy88.project2.material.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.version.MaterialActivationFact;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** Provider ports consumed when the course slice activates, renders or indexes material. */
class MaterialPortsImplTest {
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SECOND_MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final UUID SECOND_VERSION = UUID.fromString("00000000-0000-4000-8000-000000000009");
    private static final UUID SECOND_FILE = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialExtractionRepository extractions = mock(MaterialExtractionRepository.class);
    private final MaterialExtractionBlockRepository blocks = mock(MaterialExtractionBlockRepository.class);
    private final MaterialPortsImpl ports = new MaterialPortsImpl(materials, versions, files, extractions, blocks);

    @BeforeEach
    void setup() {
        when(materials.require(MATERIAL, false)).thenReturn(material(false));
        when(materials.require(MATERIAL, true)).thenReturn(material(false));
        when(files.require(FILE, false)).thenReturn(file());
        when(versions.require(VERSION, false)).thenReturn(version(MaterialVersionStatus.EDITING));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version(MaterialVersionStatus.AVAILABLE)));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
    }

    @Test
    void draftResolutionValidatesConfirmationRestrictionAndEditableStatus() {
        MaterialPorts.LogicalFile logical = ports.resolveForDraft(new CoursePorts.Subject(ACTOR),
                new MaterialPorts.DraftContext(COURSE, CONTENT, 2), MATERIAL);
        assertEquals(MATERIAL, logical.logicalFileId());
        assertEquals(MATERIAL, logical.materialId());

        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        assertEquals("FILE_NOT_CONFIRMED", failure(() -> ports.resolveForDraft(new CoursePorts.Subject(ACTOR),
                new MaterialPorts.DraftContext(COURSE, CONTENT, 2), MATERIAL)).code());

        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        when(materials.require(MATERIAL, false)).thenReturn(material(true));
        assertEquals("BINDING_RESTRICTED", failure(() -> ports.resolveForDraft(new CoursePorts.Subject(ACTOR),
                new MaterialPorts.DraftContext(COURSE, CONTENT, 2), MATERIAL)).code());
        when(materials.require(MATERIAL, false)).thenReturn(material(false));
        for (MaterialVersionStatus status : List.of(MaterialVersionStatus.SUPERSEDED, MaterialVersionStatus.OFF_SHELF,
                MaterialVersionStatus.REJECTED, MaterialVersionStatus.WITHDRAWN)) {
            when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version(status)));
            assertEquals("MATERIAL_NOT_FOUND", failure(() -> ports.resolveForDraft(new CoursePorts.Subject(ACTOR),
                    new MaterialPorts.DraftContext(COURSE, CONTENT, 2), MATERIAL)).code());
        }
        for (MaterialVersionStatus status : List.of(MaterialVersionStatus.EDITING,
                MaterialVersionStatus.PENDING_REVIEW, MaterialVersionStatus.AVAILABLE)) {
            when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version(status)));
            assertEquals(MATERIAL, ports.resolveForDraft(new CoursePorts.Subject(ACTOR),
                    new MaterialPorts.DraftContext(COURSE, CONTENT, 2), MATERIAL).logicalFileId());
        }
    }

    @Test
    void publishedResolutionRequiresAvailableConfirmedFileAndFrozenFingerprint() {
        when(materials.find(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_FOUND", failure(() -> ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                reference(CoursePorts.DisplayMode.PDF))).code());
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material(false)));
        assertEquals("MATERIAL_FILE_NOT_FOUND", failure(() -> ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                new CoursePorts.SectionReference(reference(CoursePorts.DisplayMode.PDF).binding(), FILE,
                        CoursePorts.DisplayMode.PDF))).code());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failure(() -> ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                reference(CoursePorts.DisplayMode.PDF))).code());
        MaterialVersionEntity unfrozen = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        unfrozen.submit(null, NOW);
        unfrozen.approve("hash");
        unfrozen.activate(NOW);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(unfrozen));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        assertEquals("MATERIAL_VERSION_UNFROZEN", failure(() -> ports.resolvePublished(
                new CoursePorts.Subject(ACTOR), reference(CoursePorts.DisplayMode.PDF))).code());

        MaterialVersionEntity available = version(MaterialVersionStatus.AVAILABLE);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(available));
        MaterialPorts.ConfirmedOriginal original = ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                reference(CoursePorts.DisplayMode.PDF));
        assertEquals(MATERIAL, original.logicalFileId());
        assertEquals(FILE, original.fileId());
        assertEquals(MaterialExtractions.fingerprint(file()), original.source().fileSetFingerprint());

        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure(() -> ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                reference(CoursePorts.DisplayMode.PDF))).code());
        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure(() -> ports.resolvePublished(new CoursePorts.Subject(ACTOR),
                reference(CoursePorts.DisplayMode.PDF))).code());
    }

    @Test
    void frozenForIndexValidatesCandidateEligibilityFingerprintAndExtraction() {
        PublicationPort.Candidate candidate = candidate(VERSION, MATERIAL, 1, "hash");
        PublicationPort.ExecutionKey key = new PublicationPort.ExecutionKey(candidate, 1);
        when(materials.require(MATERIAL, false)).thenReturn(material(false));
        when(versions.require(VERSION, false)).thenReturn(version(MaterialVersionStatus.EDITING));
        assertEquals("MATERIAL_VERSION_INELIGIBLE", failure(() -> ports.frozenForIndex(key)).code());

        MaterialVersionEntity approved = version(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION);
        when(versions.require(VERSION, false)).thenReturn(approved);
        assertEquals("MATERIAL_VERSION_INELIGIBLE", failure(() -> ports.frozenForIndex(
                new PublicationPort.ExecutionKey(candidate(VERSION, UUID.randomUUID(), 1, "fp"), 1))).code());
        assertEquals("MATERIAL_VERSION_INELIGIBLE", failure(() -> ports.frozenForIndex(
                new PublicationPort.ExecutionKey(candidate(VERSION, MATERIAL, 2, "fp"), 1))).code());

        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("FILE_NOT_CONFIRMED", failure(() -> ports.frozenForIndex(key)).code());
        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        assertEquals("EXTRACTION_SOURCE_MISMATCH", failure(() -> ports.frozenForIndex(key)).code());

        String fingerprint = MaterialExtractions.fingerprint(file());
        MaterialVersionEntity frozen = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        frozen.submit(fingerprint, NOW);
        frozen.approve("hash");
        when(versions.require(VERSION, false)).thenReturn(frozen);
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        when(extractions.latest(VERSION)).thenReturn(Optional.empty());
        assertEquals("EXTRACTION_NOT_READY", failure(() -> ports.frozenForIndex(key)).code());
        MaterialExtractionEntity failed = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 1, NOW);
        failed.failed("bad", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(failed));
        assertEquals("EXTRACTION_FAILED", failure(() -> ports.frozenForIndex(key)).code());
        MaterialExtractionEntity waiting = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 1, NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(waiting));
        assertEquals("EXTRACTION_NOT_READY", failure(() -> ports.frozenForIndex(key)).code());
        MaterialExtractionEntity stale = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "stale", 1,
                NOW);
        stale.ready(1, 10, "hash", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(stale));
        assertEquals("EXTRACTION_SOURCE_MISMATCH", failure(() -> ports.frozenForIndex(key)).code());

        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 1, NOW);
        ready.ready(1, 10, "hash", NOW);
        when(extractions.latest(VERSION)).thenReturn(Optional.of(ready));
        when(blocks.byExtraction(ready.id())).thenReturn(List.of(new MaterialExtractionBlockEntity(ready.id(), 1,
                "PAGE", "p=1", FILE, OBJECT, "text")));
        assertEquals("EXTRACTION_SOURCE_MISMATCH", failure(() -> ports.frozenForIndex(
                new PublicationPort.ExecutionKey(candidate(VERSION, MATERIAL, 1, fingerprint), 1))).code());
        MaterialPorts.FrozenMaterial material = ports.frozenForIndex(key);
        assertEquals(1, material.extractionAttempt());
        assertEquals("hash", material.contentHash());
        assertEquals("p=1", material.blocks().getFirst().unitRef());
        assertEquals(VERSION, material.source().materialVersionId());
        assertEquals(key.candidate().publicationEpoch(), material.source().publicationEpoch());
    }

    @Test
    void activeProjectionSkipsMissingOrUnconfirmedMaterials() {
        MaterialEntity missing = material(false);
        MaterialEntity noVersion = new MaterialEntity(UUID.randomUUID(), "No version", ACTOR, NOW);
        MaterialEntity noFile = new MaterialEntity(UUID.randomUUID(), "No file", ACTOR, NOW);
        MaterialEntity unconfirmed = new MaterialEntity(UUID.randomUUID(), "Issued", ACTOR, NOW);
        MaterialEntity valid = new MaterialEntity(UUID.randomUUID(), "Valid", ACTOR, NOW);
        when(materials.find(missing.id(), false)).thenReturn(Optional.empty());
        when(materials.find(noVersion.id(), false)).thenReturn(Optional.of(noVersion));
        when(materials.find(noFile.id(), false)).thenReturn(Optional.of(noFile));
        when(materials.find(unconfirmed.id(), false)).thenReturn(Optional.of(unconfirmed));
        when(materials.find(valid.id(), false)).thenReturn(Optional.of(valid));
        when(versions.available(noVersion.id(), false)).thenReturn(Optional.empty());
        MaterialVersionEntity noFileVersion = new MaterialVersionEntity(UUID.randomUUID(), noFile.id(), 1, "v1", ACTOR,
                NOW);
        when(versions.available(noFile.id(), false)).thenReturn(Optional.of(noFileVersion));
        when(files.active(noFileVersion.id(), false)).thenReturn(Optional.empty());
        MaterialVersionEntity unconfirmedVersion = new MaterialVersionEntity(UUID.randomUUID(), unconfirmed.id(), 1,
                "v1", ACTOR, NOW);
        when(versions.available(unconfirmed.id(), false)).thenReturn(Optional.of(unconfirmedVersion));
        MaterialFileEntity issued = new MaterialFileEntity(FILE, unconfirmedVersion.id(), UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        when(files.active(unconfirmedVersion.id(), false)).thenReturn(Optional.of(issued));
        MaterialVersionEntity validVersion = new MaterialVersionEntity(UUID.randomUUID(), valid.id(), 1, "v1", ACTOR,
                NOW);
        when(versions.available(valid.id(), false)).thenReturn(Optional.of(validVersion));
        MaterialFileEntity validFile = confirmed(validVersion.id());
        when(files.active(validVersion.id(), false)).thenReturn(Optional.of(validFile));

        List<MaterialPorts.ActiveMaterial> active = ports.activeProjection(List.of(missing.id(), noVersion.id(),
                noFile.id(), unconfirmed.id(), valid.id()));
        assertEquals(1, active.size());
        assertEquals(valid.id(), active.getFirst().materialId());
    }

    @Test
    void lockAndValidateAcceptsEmptyAndPureBindingTargets() {
        assertTrue(ports.lockAndValidate(List.of()).orElseThrow().isEmpty());
        verify(materials, never()).lockByIds(anyList());
        verify(versions, never()).lockAvailableByMaterialIds(anyList());
        verify(files, never()).activationFacts(anyList());

        MaterialPorts.ActivationTarget pure = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        MaterialEntity cached = material(MATERIAL, "Cached", null, true);
        MaterialVersionEntity cachedVersion = version(MaterialVersionStatus.EDITING);
        MaterialFileEntity file = confirmed(VERSION);
        MaterialActivationFact fact = new MaterialActivationFact(MATERIAL, "Latest", 4, false, ACTOR,
                VERSION, MaterialExtractions.fingerprint(file), FILE, OBJECT, "application/pdf");
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(cached));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(cachedVersion));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of(fact));

        List<MaterialPorts.ActivationEvidence> evidence = ports.lockAndValidate(List.of(pure)).orElseThrow();
        assertEquals(1, evidence.size());
        assertEquals(pure, evidence.getFirst().target());
        assertEquals(VERSION, evidence.getFirst().material().materialVersionId());
        assertEquals("Latest", evidence.getFirst().material().name());
        assertEquals(4, evidence.getFirst().material().sourceRevision());
        assertEquals(fact.fileSetFingerprint(), evidence.getFirst().material().fileSetFingerprint());
        assertEquals(FILE, evidence.getFirst().fileId());
        verify(materials).lockByIds(List.of(MATERIAL));
        verify(versions).lockAvailableByMaterialIds(List.of(MATERIAL));
        verify(files).activationFacts(List.of(VERSION));
    }

    @Test
    void lockAndValidateLocksDeduplicatedMaterialsAndVersionsInStableIdOrder() {
        UUID materialLow = UUID.fromString("00000000-0000-4000-8000-000000000101");
        UUID materialHigh = UUID.fromString("00000000-0000-4000-8000-000000000201");
        UUID versionForHigh = UUID.fromString("00000000-0000-4000-8000-000000000091");
        UUID fileForHigh = UUID.fromString("00000000-0000-4000-8000-000000000092");
        UUID versionForLow = UUID.fromString("00000000-0000-4000-8000-000000000191");
        UUID fileForLow = UUID.fromString("00000000-0000-4000-8000-000000000192");
        MaterialEntity low = material(materialLow, "Low", ACTOR, false);
        MaterialEntity high = material(materialHigh, "High", ACTOR, false);
        MaterialFileEntity highFile = confirmed(fileForHigh, versionForHigh, "application/pdf");
        MaterialFileEntity lowFile = confirmed(fileForLow, versionForLow, "application/pdf");
        MaterialVersionEntity highVersion = availableVersion(versionForHigh, materialHigh,
                MaterialExtractions.fingerprint(highFile));
        MaterialVersionEntity lowVersion = availableVersion(versionForLow, materialLow,
                MaterialExtractions.fingerprint(lowFile));
        MaterialActivationFact highFact = fact(high, highVersion, highFile);
        MaterialActivationFact lowFact = fact(low, lowVersion, lowFile);
        MaterialPorts.ActivationTarget highReference = new MaterialPorts.ActivationTarget(materialHigh,
                materialHigh, CoursePorts.DisplayMode.PDF);
        MaterialPorts.ActivationTarget lowPure = new MaterialPorts.ActivationTarget(materialLow, null, null);
        MaterialPorts.ActivationTarget highPure = new MaterialPorts.ActivationTarget(materialHigh, null, null);
        when(materials.lockByIds(List.of(materialLow, materialHigh))).thenReturn(List.of(low, high));
        when(versions.lockAvailableByMaterialIds(List.of(materialLow, materialHigh)))
                .thenReturn(List.of(highVersion, lowVersion));
        when(files.activationFacts(List.of(versionForHigh, versionForLow)))
                .thenReturn(List.of(highFact, lowFact));

        List<MaterialPorts.ActivationEvidence> evidence = ports.lockAndValidate(List.of(highReference, lowPure,
                highPure)).orElseThrow();
        assertEquals(3, evidence.size());
        assertEquals(lowPure, evidence.get(0).target());
        assertEquals(fileForLow, evidence.get(0).fileId());
        assertEquals(versionForLow, evidence.get(0).material().materialVersionId());
        assertEquals(highReference, evidence.get(1).target());
        assertEquals(fileForHigh, evidence.get(1).fileId());
        assertEquals(versionForHigh, evidence.get(1).material().materialVersionId());
        assertEquals(highPure, evidence.get(2).target());
        assertEquals(fileForHigh, evidence.get(2).fileId());
        InOrder order = inOrder(materials, versions, files);
        order.verify(materials).lockByIds(List.of(materialLow, materialHigh));
        order.verify(versions).lockAvailableByMaterialIds(List.of(materialLow, materialHigh));
        order.verify(files).activationFacts(List.of(versionForHigh, versionForLow));
    }

    @Test
    void lockAndValidateReturnsEmptyWhenAnyLockedTargetIsMissing() {
        MaterialPorts.ActivationTarget target = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of());
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());
        verify(versions, never()).lockAvailableByMaterialIds(anyList());

        UUID second = UUID.fromString("00000000-0000-4000-8000-000000000008");
        MaterialPorts.ActivationTarget secondTarget = new MaterialPorts.ActivationTarget(second, null, null);
        MaterialEntity material = material(false);
        MaterialEntity secondMaterial = material(second, "Second", ACTOR, false);
        when(materials.lockByIds(List.of(MATERIAL, second))).thenReturn(List.of(material));
        assertTrue(ports.lockAndValidate(List.of(target, secondTarget)).isEmpty());
        verify(versions, never()).lockAvailableByMaterialIds(anyList());

        when(materials.lockByIds(List.of(MATERIAL, second))).thenReturn(List.of(material, secondMaterial));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL, second))).thenReturn(List.of());
        assertTrue(ports.lockAndValidate(List.of(target, secondTarget)).isEmpty());
        verify(files, never()).activationFacts(anyList());
    }

    @Test
    void lockAndValidateReturnsEmptyWithoutPartialEvidenceWhenOriginalIsMissing() {
        MixedBatch batch = stubValidMixedBatch();
        assertEquals(2, ports.lockAndValidate(batch.targets()).orElseThrow().size());

        when(files.activationFacts(List.of(VERSION, SECOND_VERSION)))
                .thenReturn(List.of(batch.firstFact()));

        assertTrue(ports.lockAndValidate(batch.targets()).isEmpty());
    }

    @Test
    void lockAndValidateReturnsEmptyWithoutPartialEvidenceWhenOneMaterialIsRestricted() {
        MixedBatch batch = stubValidMixedBatch();
        assertEquals(2, ports.lockAndValidate(batch.targets()).orElseThrow().size());

        when(files.activationFacts(List.of(VERSION, SECOND_VERSION)))
                .thenReturn(List.of(batch.firstFact(), restricted(batch.secondFact())));

        assertTrue(ports.lockAndValidate(batch.targets()).isEmpty());
    }

    @Test
    void lockAndValidateRejectsIneligibleMaterialVersionAndOriginal() {
        MaterialPorts.ActivationTarget target = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        MaterialVersionEntity available = version(MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity file = confirmed(VERSION);
        String fingerprint = MaterialExtractions.fingerprint(file);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material(true)));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(available));
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(material(true), available, file)));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material(false)));
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(material(MATERIAL, "Notes", null, false), available, file)));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        MaterialVersionEntity noFingerprint = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        noFingerprint.submit(null, NOW);
        noFingerprint.approve("hash");
        noFingerprint.activate(NOW);
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(noFingerprint));
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(material(false), noFingerprint, file)));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        MaterialVersionEntity superseded = version(MaterialVersionStatus.SUPERSEDED);
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(superseded));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of());
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(available));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of());
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        MaterialFileEntity withoutObject = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 10, NOW);
        withoutObject.confirm(null, 10, "checksum");
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(material(false), available, withoutObject)));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(new MaterialActivationFact(MATERIAL, "Notes", 0, false, ACTOR,
                        UUID.randomUUID(), fingerprint, FILE, OBJECT, "application/pdf")));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(new MaterialActivationFact(SECOND_MATERIAL, "Notes", 0, false, ACTOR,
                        VERSION, fingerprint, FILE, OBJECT, "application/pdf")));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());

        MaterialVersionEntity stale = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        stale.submit("stale", NOW);
        stale.approve("hash");
        stale.activate(NOW);
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(stale));
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(material(false), stale, file)));
        assertTrue(ports.lockAndValidate(List.of(target)).isEmpty());
    }

    @Test
    void pendingActivationAllowsAvailableSiblingsButRequiresEveryMissingTargetToBePending() {
        MaterialPorts.ActivationTarget first = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        MaterialPorts.ActivationTarget second = new MaterialPorts.ActivationTarget(SECOND_MATERIAL, null, null);
        MaterialVersionEntity pending = version(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION);
        MaterialVersionEntity available = availableVersion(SECOND_VERSION, SECOND_MATERIAL,
                MaterialExtractions.fingerprint(confirmed(SECOND_FILE, SECOND_VERSION, "application/pdf")));
        MaterialActivationFact pendingFact = fact(material(false), pending, file());
        MaterialActivationFact availableFact = fact(material(SECOND_MATERIAL, "Second", ACTOR, false), available,
                confirmed(SECOND_FILE, SECOND_VERSION, "application/pdf"));
        when(files.pendingActivationFacts(List.of(MATERIAL, SECOND_MATERIAL))).thenReturn(List.of(pendingFact));
        when(files.activationFactsByMaterialIds(List.of(MATERIAL, SECOND_MATERIAL)))
                .thenReturn(List.of(availableFact));
        assertTrue(ports.hasPendingActivation(List.of(first, second)));

        when(files.pendingActivationFacts(List.of(MATERIAL, SECOND_MATERIAL))).thenReturn(List.of());
        assertFalse(ports.hasPendingActivation(List.of(first, second)));
        when(files.pendingActivationFacts(List.of(MATERIAL, SECOND_MATERIAL)))
                .thenReturn(List.of(fact(material(true), pending, file())));
        assertFalse(ports.hasPendingActivation(List.of(first, second)));
    }

    @Test
    void lockAndValidateRejectsHalfSpecifiedAndPhysicalFileReferences() {
        MaterialPorts.ActivationTarget pure = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, null,
                CoursePorts.DisplayMode.PDF))).isEmpty());
        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL, null)))
                .isEmpty());
        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, FILE,
                CoursePorts.DisplayMode.PDF))).isEmpty());
        assertTrue(ports.lockAndValidate(List.of(pure, new MaterialPorts.ActivationTarget(MATERIAL, UUID.randomUUID(),
                CoursePorts.DisplayMode.PDF))).isEmpty());
        verify(materials, never()).lockByIds(anyList());
        verify(versions, never()).lockAvailableByMaterialIds(anyList());
        verify(files, never()).activationFacts(anyList());
    }

    @Test
    void lockAndValidateValidatesReferenceLogicalIdAndDisplayMode() {
        MaterialEntity material = material(false);
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity file = confirmed(VERSION);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(version));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of(fact(material, version, file)));

        MaterialPorts.ActivationTarget pdfReference = new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL,
                CoursePorts.DisplayMode.PDF);
        MaterialPorts.ActivationTarget downloadReference = new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL,
                CoursePorts.DisplayMode.DOWNLOAD);
        List<MaterialPorts.ActivationEvidence> evidence = ports.lockAndValidate(List.of(pdfReference,
                downloadReference)).orElseThrow();
        assertEquals(2, evidence.size());
        assertEquals(pdfReference, evidence.get(0).target());
        assertEquals(downloadReference, evidence.get(1).target());
        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL,
                CoursePorts.DisplayMode.IMAGE))).isEmpty());
        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, FILE,
                CoursePorts.DisplayMode.PDF))).isEmpty());
    }

    @Test
    void lockAndValidatePropagatesRepositoryFailures() {
        MaterialPorts.ActivationTarget target = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        IllegalStateException failure = new IllegalStateException("database unavailable");
        when(materials.lockByIds(List.of(MATERIAL))).thenThrow(failure).thenReturn(List.of(material(false)));
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> ports.lockAndValidate(List.of(target))));
        verify(versions, never()).lockAvailableByMaterialIds(anyList());

        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenThrow(failure)
                .thenReturn(List.of(version(MaterialVersionStatus.AVAILABLE)));
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> ports.lockAndValidate(List.of(target))));
        verify(files, never()).activationFacts(anyList());

        when(files.activationFacts(List.of(VERSION))).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> ports.lockAndValidate(List.of(target))));
    }

    private static MaterialFailure failure(org.junit.jupiter.api.function.Executable executable) {
        return assertThrows(MaterialFailure.class, executable);
    }

    private MixedBatch stubValidMixedBatch() {
        MaterialEntity firstMaterial = material(false);
        MaterialEntity secondMaterial = material(SECOND_MATERIAL, "Second", ACTOR, false);
        MaterialFileEntity firstFile = confirmed(VERSION);
        MaterialFileEntity secondFile = confirmed(SECOND_FILE, SECOND_VERSION, "application/pdf");
        MaterialVersionEntity firstVersion = availableVersion(VERSION, MATERIAL,
                MaterialExtractions.fingerprint(firstFile));
        MaterialVersionEntity secondVersion = availableVersion(SECOND_VERSION, SECOND_MATERIAL,
                MaterialExtractions.fingerprint(secondFile));
        MaterialActivationFact firstFact = fact(firstMaterial, firstVersion, firstFile);
        MaterialActivationFact secondFact = fact(secondMaterial, secondVersion, secondFile);
        MaterialPorts.ActivationTarget first = new MaterialPorts.ActivationTarget(MATERIAL, null, null);
        MaterialPorts.ActivationTarget second = new MaterialPorts.ActivationTarget(SECOND_MATERIAL, null, null);
        when(materials.lockByIds(List.of(MATERIAL, SECOND_MATERIAL)))
                .thenReturn(List.of(firstMaterial, secondMaterial));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL, SECOND_MATERIAL)))
                .thenReturn(List.of(firstVersion, secondVersion));
        when(files.activationFacts(List.of(VERSION, SECOND_VERSION)))
                .thenReturn(List.of(firstFact, secondFact));
        return new MixedBatch(firstFact, secondFact, List.of(first, second));
    }

    private record MixedBatch(MaterialActivationFact firstFact, MaterialActivationFact secondFact,
            List<MaterialPorts.ActivationTarget> targets) { }

    private static MaterialActivationFact fact(MaterialEntity material, MaterialVersionEntity version,
            MaterialFileEntity file) {
        return new MaterialActivationFact(material.id(), material.name(), material.sourceRevision(),
                material.restrictNewBinding(), material.currentMaintainerId(), version.id(),
                version.fileSetFingerprint(), file.id(), file.objectId(), file.mediaType());
    }

    private static MaterialActivationFact restricted(MaterialActivationFact fact) {
        return new MaterialActivationFact(fact.materialId(), fact.materialName(), fact.sourceRevision(), true,
                fact.currentMaintainerId(), fact.versionId(), fact.fileSetFingerprint(), fact.fileId(),
                fact.objectId(), fact.mediaType());
    }

    private static PublicationPort.Candidate candidate(UUID versionId, UUID materialId, long epoch, String digest) {
        return new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, materialId, versionId, epoch, digest);
    }

    private static CoursePorts.SectionReference reference(CoursePorts.DisplayMode mode) {
        return new CoursePorts.SectionReference(new CoursePorts.Binding(UUID.randomUUID(),
                new CoursePorts.SectionContext(COURSE, CONTENT, UUID.randomUUID()), MATERIAL), MATERIAL, mode);
    }

    private static MaterialEntity material(boolean restrict) {
        return material(MATERIAL, "Notes", ACTOR, restrict);
    }

    private static MaterialEntity material(UUID id, String name, UUID maintainer, boolean restrict) {
        MaterialEntity material = new MaterialEntity(id, name, maintainer, NOW);
        if (restrict) {
            material.restrict(true);
        }
        return material;
    }

    private static MaterialFileEntity file() {
        return confirmed(VERSION);
    }

    private static MaterialFileEntity confirmed(UUID versionId) {
        return confirmed(FILE, versionId, "application/pdf");
    }

    private static MaterialFileEntity confirmed(UUID id, UUID versionId, String mediaType) {
        MaterialFileEntity file = new MaterialFileEntity(id, versionId, UUID.randomUUID(), "a.pdf", mediaType, 10,
                NOW);
        file.confirm(OBJECT, 10, "checksum");
        return file;
    }

    private static MaterialVersionEntity availableVersion(UUID id, UUID materialId, String fingerprint) {
        MaterialVersionEntity version = new MaterialVersionEntity(id, materialId, 1, "v1", ACTOR, NOW);
        version.submit(fingerprint, NOW);
        version.approve("hash");
        version.activate(NOW);
        return version;
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        if (status != MaterialVersionStatus.EDITING) {
            String fingerprint = List.of(MaterialVersionStatus.AVAILABLE, MaterialVersionStatus.SUPERSEDED,
                    MaterialVersionStatus.OFF_SHELF, MaterialVersionStatus.APPROVED_PENDING_PUBLICATION)
                    .contains(status) ? MaterialExtractions.fingerprint(file()) : "fp";
            version.submit(fingerprint, NOW);
        }
        if (List.of(MaterialVersionStatus.AVAILABLE, MaterialVersionStatus.SUPERSEDED,
                MaterialVersionStatus.OFF_SHELF, MaterialVersionStatus.APPROVED_PENDING_PUBLICATION).contains(status)) {
            version.approve("hash");
        }
        if (status == MaterialVersionStatus.AVAILABLE || status == MaterialVersionStatus.SUPERSEDED
                || status == MaterialVersionStatus.OFF_SHELF) {
            version.activate(NOW);
        }
        if (status == MaterialVersionStatus.SUPERSEDED) {
            version.supersede();
        }
        if (status == MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        if (status == MaterialVersionStatus.REJECTED) {
            version.reject();
        }
        if (status == MaterialVersionStatus.WITHDRAWN) {
            version.withdraw("reason", NOW);
        }
        return version;
    }
}
