package io.github.iy88.project2.material;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.access.MaterialPortsImpl;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.review.MaterialReviewEntity;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.review.MaterialReviews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialActivationFact;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

/** Review approval, verified index receipt activation and the course activation port. */
class MaterialPublishingTest {
    private static final UUID REVIEWER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OLD_VERSION = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialReviewRepository reviews = mock(MaterialReviewRepository.class);
    private final MaterialExtractionRepository extractionRepository = mock(MaterialExtractionRepository.class);
    private final MaterialVersions versionService = mock(MaterialVersions.class);
    private final MaterialChangeLogRepository changes = mock(MaterialChangeLogRepository.class);
    private final PublicationPort publications = mock(PublicationPort.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<PublicationPort> publicationProvider = mock(ObjectProvider.class);
    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);

    @BeforeEach
    void setup() {
        when(publicationProvider.getIfAvailable()).thenReturn(publications);
        when(publications.requestRetry(any(), any())).thenReturn(
                new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL,
                        MATERIAL, VERSION, 1, "fp"), 2));
    }

    @Test
    void approvalRegistersThePublicationIntentWithoutSwitchingThePointer() {
        MaterialVersionEntity version = pendingVersion();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(reviews.byVersion(VERSION)).thenReturn(Optional.empty());
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        MaterialExtractionEntity extraction = readyExtraction();
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(extraction));
        when(versionService.management(REVIEWER, true, MATERIAL)).thenReturn(null);
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        service.decide(REVIEWER, "ADMIN", VERSION, "APPROVE", null, null, NOW);

        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, version.status());
        ArgumentCaptor<PublicationPort.Intent> captor = ArgumentCaptor.forClass(PublicationPort.Intent.class);
        verify(tasks).indexWrite(captor.capture(), eq(NOW));
        var intent = captor.getValue();
        assertEquals(PublicationPort.Kind.MATERIAL, intent.candidate().kind());
        assertEquals(MATERIAL, intent.candidate().subjectId());
        assertEquals(VERSION, intent.candidate().candidateId());
        assertEquals(1, intent.candidate().publicationEpoch());
        assertEquals("fp", intent.candidate().inputDigest());
        assertEquals(0L, intent.sourceRevision());
        assertEquals("fp", intent.fileSetFingerprint());
        verify(publications, never()).register(any());
    }

    @Test
    void approvalRequiresReadyExtractionForTheFrozenFingerprint() {
        MaterialVersionEntity version = pendingVersion();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(reviews.byVersion(VERSION)).thenReturn(Optional.empty());
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        MaterialExtractionEntity stale = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                "another-fingerprint", 0, NOW);
        stale.ready(1, 1, "hash", NOW);
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(stale));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.decide(REVIEWER, "ADMIN", VERSION, "APPROVE", null, null, NOW));
        assertEquals("EXTRACTION_NOT_READY", failure.code());
    }

    @Test
    void replayingAnApprovalDoesNotEnqueueAnotherIndexWrite() {
        MaterialVersionEntity version = pendingVersion();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(reviews.byVersion(VERSION)).thenReturn(Optional.of(new MaterialReviewEntity(UUID.randomUUID(),
                VERSION, io.github.iy88.project2.material.kernel.MaterialReviewDecision.APPROVED, null, null,
                REVIEWER, "ADMIN", NOW)));
        when(versionService.management(REVIEWER, true, MATERIAL)).thenReturn(null);
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        service.decide(REVIEWER, "ADMIN", VERSION, "APPROVE", null, null, NOW);

        verify(tasks, never()).indexWrite(any(), any());
    }

    @Test
    void aVerifiedReceiptActivatesTheCandidateAndSupersedesTheCurrentVersion() {
        MaterialEntity material = material();
        MaterialFileEntity file = confirmedFile();
        String fingerprint = MaterialExtractions.fingerprint(file);
        MaterialVersionEntity candidate = pendingVersion();
        candidate.refreeze(fingerprint);
        candidate.approve();
        MaterialVersionEntity current = availableVersion(OLD_VERSION, 1);
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(current));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 0, NOW);
        ready.ready(1, 10, "hash", NOW);
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(ready));
        var candidateKey = new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, fingerprint);
        var execution = new PublicationPort.ExecutionKey(candidateKey, 1);
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope", 1, 1, "digest"), null)));
        var oldKey = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, OLD_VERSION, 0, "fp");
        var oldExecution = new PublicationPort.ExecutionKey(oldKey, 1);
        when(publications.lockLatestReceipt(oldKey)).thenReturn(Optional.of(new PublicationPort.Receipt(
                oldExecution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "old-scope", 1, 1, "digest"), null)));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertTrue(service.applyVerifiedReceipt(VERSION, 1, NOW));

        assertEquals(MaterialVersionStatus.AVAILABLE, candidate.status());
        assertEquals(MaterialVersionStatus.SUPERSEDED, current.status());
        assertEquals(1, material.sourceRevision());
        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));
        verify(versions).flush();
        verify(publications).lockCurrentReceipt(execution);
        verify(publications, times(1)).visibilityChanged();
        verify(tasks).indexCleanup(new PublicationPort.RetiredScope(oldKey, "old-scope"), NOW);
    }

    @Test
    void aReceiptForANonPendingVersionIsIgnored() {
        MaterialVersionEntity version = pendingVersion();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, true)).thenReturn(material());
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));
    }

    @Test
    void anUnverifiedReceiptLeavesTheMaterialPointerUnchanged() {
        MaterialEntity material = material();
        MaterialFileEntity file = confirmedFile();
        String fingerprint = MaterialExtractions.fingerprint(file);
        MaterialVersionEntity candidate = pendingVersion();
        candidate.refreeze(fingerprint);
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        var candidateKey = new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, fingerprint);
        var execution = new PublicationPort.ExecutionKey(candidateKey, 1);
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.RETRYABLE_FAILURE, null, "TIMEOUT")));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));
        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, candidate.status());
        assertEquals(0, material.sourceRevision());
        verify(publications, never()).visibilityChanged();
    }

    @Test
    void aVerifiedReceiptThatNoLongerMatchesTheFrozenSourceIsRetiredInsteadOfSwitched() {
        MaterialEntity material = material();
        MaterialVersionEntity candidate = pendingVersion();
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        var candidateKey = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1,
                "fp");
        var execution = new PublicationPort.ExecutionKey(candidateKey, 1);
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope-1", 1, 1, "digest"), null)));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));
        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, candidate.status());
        verify(tasks).indexCleanup(new PublicationPort.RetiredScope(candidateKey, "scope-1"), NOW);
        verify(publications, never()).retire(any());
        verify(publications, never()).visibilityChanged();
    }

    @Test
    void aStaleAttemptReceiptNeverActivatesOrRetiresTheCurrentCandidate() {
        MaterialEntity material = material();
        MaterialFileEntity file = confirmedFile();
        String fingerprint = MaterialExtractions.fingerprint(file);
        MaterialVersionEntity candidate = pendingVersion();
        candidate.refreeze(fingerprint);
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        var candidateKey = new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, fingerprint);
        var expected = new PublicationPort.ExecutionKey(candidateKey, 1);
        var staleExecution = new PublicationPort.ExecutionKey(candidateKey, 2);
        when(publications.lockCurrentReceipt(expected)).thenReturn(Optional.of(new PublicationPort.Receipt(
                staleExecution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope-2", 1, 1, "digest"), null)));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));

        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, candidate.status());
        assertEquals(0, material.sourceRevision());
        verify(tasks, never()).indexCleanup(any(), any());
        verify(publications, never()).visibilityChanged();
    }

    @Test
    void anAbsentCurrentReceiptLeavesTheCandidatePending() {
        MaterialEntity material = material();
        MaterialVersionEntity candidate = pendingVersion();
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        var candidateKey = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, "fp");
        when(publications.lockCurrentReceipt(new PublicationPort.ExecutionKey(candidateKey, 1)))
                .thenReturn(Optional.empty());
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.applyVerifiedReceipt(VERSION, 1, NOW));
        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, candidate.status());
        verify(publications, never()).visibilityChanged();
    }

    @Test
    void recoverySweepAppliesTheActualLatestVerifiedReceiptAndAdvancesVisibility() {
        MaterialEntity material = material();
        MaterialFileEntity file = confirmedFile();
        String fingerprint = MaterialExtractions.fingerprint(file);
        MaterialVersionEntity candidate = pendingVersion();
        candidate.refreeze(fingerprint);
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(versions.available(MATERIAL, true)).thenReturn(Optional.empty());
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 0, NOW);
        ready.ready(1, 10, "hash", NOW);
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(ready));
        var candidateKey = new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, fingerprint);
        var execution = new PublicationPort.ExecutionKey(candidateKey, 3);
        when(publications.lockLatestReceipt(candidateKey)).thenReturn(Optional.of(new PublicationPort.Receipt(
                execution, PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope-3", 1, 1, "digest"), null)));
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertTrue(service.recoverVerifiedReceipt(VERSION, NOW));

        assertEquals(MaterialVersionStatus.AVAILABLE, candidate.status());
        assertEquals(1, material.sourceRevision());
        verify(publications).lockLatestReceipt(candidateKey);
        verify(publications).visibilityChanged();
    }

    @Test
    void recoveryWithoutTheSearchProviderLeavesTheCandidatePending() {
        MaterialEntity material = material();
        MaterialVersionEntity candidate = pendingVersion();
        candidate.approve();
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        when(materials.require(MATERIAL, true)).thenReturn(material);
        when(publicationProvider.getIfAvailable()).thenReturn(null);
        MaterialReviews service = new MaterialReviews(materials, versions, files, reviews, extractionRepository,
                versionService, changes, publicationProvider, objects, tasks);

        assertFalse(service.recoverVerifiedReceipt(VERSION, NOW));
        assertEquals(MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, candidate.status());
    }

    @Test
    void frozenForIndexRejectsACandidateThatIsNoLongerPendingPublication() {
        MaterialPortsImpl ports = ports();
        MaterialVersionEntity available = availableVersion(VERSION, 1);
        when(versions.require(VERSION, false)).thenReturn(available);
        when(materials.require(MATERIAL, false)).thenReturn(material());
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, "fp"), 1);

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> ports.frozenForIndex(execution));
        assertEquals("MATERIAL_VERSION_INELIGIBLE", failure.code());
    }

    @Test
    void frozenForIndexRejectsAnExtractionFromAnotherSourceFingerprint() {
        MaterialPortsImpl ports = ports();
        MaterialFileEntity file = confirmedFile();
        String fingerprint = MaterialExtractions.fingerprint(file);
        MaterialVersionEntity candidate = pendingVersion();
        candidate.refreeze(fingerprint);
        candidate.approve();
        when(versions.require(VERSION, false)).thenReturn(candidate);
        when(materials.require(MATERIAL, false)).thenReturn(material());
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        MaterialExtractionEntity stale = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                "another-fingerprint", 0, NOW);
        stale.ready(1, 1, "hash", NOW);
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(stale));
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(
                PublicationPort.Kind.MATERIAL, MATERIAL, VERSION, 1, fingerprint), 1);

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> ports.frozenForIndex(execution));
        assertEquals("EXTRACTION_SOURCE_MISMATCH", failure.code());
    }

    @Test
    void courseActivationRejectsATargetWithoutAnAvailableVersion() {
        MaterialPortsImpl ports = ports();
        MaterialEntity material = material();
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of());

        Optional<List<MaterialPorts.ActivationEvidence>> result = ports.lockAndValidate(List.of(
                new MaterialPorts.ActivationTarget(MATERIAL, null, null)));

        assertTrue(result.isEmpty());
    }

    @Test
    void courseActivationRejectsARestrictedOrFingerprintMismatchedTarget() {
        MaterialPortsImpl ports = ports();
        MaterialEntity restricted = material();
        restricted.restrict(true);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(restricted));
        MaterialFileEntity original = confirmedFile();
        MaterialVersionEntity eligible = availableVersion(VERSION, 1);
        eligible.refreeze(MaterialExtractions.fingerprint(original));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(eligible));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of(fact(restricted, eligible, original)));

        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, null, null)))
                .isEmpty());

        MaterialEntity normal = material();
        MaterialVersionEntity version = availableVersion(VERSION, 1);
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(normal));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(version));
        when(files.activationFacts(List.of(VERSION)))
                .thenReturn(List.of(fact(normal, version, confirmedFile())));

        assertTrue(ports.lockAndValidate(List.of(new MaterialPorts.ActivationTarget(MATERIAL, null, null)))
                .isEmpty());
    }

    @Test
    void courseActivationReturnsEvidenceForAnEligibleFileReference() {
        MaterialPortsImpl ports = ports();
        MaterialEntity material = material();
        MaterialVersionEntity version = availableVersion(VERSION, 1);
        MaterialFileEntity file = confirmedFile();
        version.refreeze(MaterialExtractions.fingerprint(file));
        when(materials.lockByIds(List.of(MATERIAL))).thenReturn(List.of(material));
        when(versions.lockAvailableByMaterialIds(List.of(MATERIAL))).thenReturn(List.of(version));
        when(files.activationFacts(List.of(VERSION))).thenReturn(List.of(fact(material, version, file)));

        Optional<List<MaterialPorts.ActivationEvidence>> result = ports.lockAndValidate(List.of(
                new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL, CoursePorts.DisplayMode.PDF)));

        assertTrue(result.isPresent());
        assertEquals(1, result.get().size());
        assertEquals(FILE, result.get().getFirst().fileId());
        assertEquals(MATERIAL, result.get().getFirst().target().logicalFileId());
    }

    private MaterialPortsImpl ports() {
        return new MaterialPortsImpl(materials, versions, files, extractionRepository,
                mock(MaterialExtractionBlockRepository.class));
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", REVIEWER, NOW);
    }

    private static MaterialActivationFact fact(MaterialEntity material, MaterialVersionEntity version,
            MaterialFileEntity file) {
        return new MaterialActivationFact(material.id(), material.name(), material.sourceRevision(),
                material.restrictNewBinding(), material.currentMaintainerId(), version.id(),
                version.fileSetFingerprint(), file.id(), file.objectId(), file.mediaType());
    }

    private static MaterialVersionEntity pendingVersion() {
        var version = new MaterialVersionEntity(VERSION, MATERIAL, 2, "v2", REVIEWER, NOW);
        version.submit("fp", NOW);
        return version;
    }

    private static MaterialVersionEntity availableVersion(UUID id, int number) {
        var version = new MaterialVersionEntity(id, MATERIAL, number, "v" + number, REVIEWER, NOW);
        version.submit("fp", NOW);
        version.approve();
        version.activate(NOW);
        return version;
    }

    private static MaterialFileEntity confirmedFile() {
        var file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf", "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        return file;
    }

    private static MaterialExtractionEntity readyExtraction() {
        var extraction = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL, "fp", 0, NOW);
        extraction.ready(1, 10, "hash", NOW);
        return extraction;
    }
}
