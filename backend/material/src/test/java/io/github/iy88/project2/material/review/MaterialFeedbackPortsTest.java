package io.github.iy88.project2.material.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialReviewDecision;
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

/** Material evidence for feedback targets and the student-visible revision receipts. */
class MaterialFeedbackPortsTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID OLD_VERSION = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID FEEDBACK = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialReviewRepository reviews = mock(MaterialReviewRepository.class);
    private final MaterialFeedbackRevisionRepository feedbackRevisions = mock(MaterialFeedbackRevisionRepository.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private MaterialFeedbackPorts service;

    @BeforeEach
    void setup() {
        service = new MaterialFeedbackPorts(materials, versions, files, reviews, feedbackRevisions, accounts, ports);
    }

    @Test
    void resolvesTheFixedEvidenceForAVisibleMaterialVersion() {
        MaterialVersionEntity version = availableVersion(VERSION);
        MaterialEntity material = material();
        MaterialFileEntity file = confirmedFile();
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        when(ports.activeProjection(any(), any())).thenReturn(projectionWithBinding());
        when(accounts.eligibleMaintainer(ACTOR)).thenReturn(true);

        FeedbackPorts.Evidence evidence = service.resolve(new CoursePorts.Subject(ACTOR),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null), List.of());

        assertEquals("Notes", evidence.label());
        assertEquals(FILE, evidence.fileId());
        assertEquals(List.of(new FeedbackPorts.RelatedMaterial(MATERIAL, VERSION)),
                evidence.authorizedMaterials());
        assertEquals(List.of(ACTOR), evidence.currentMaintainerIds());
    }

    @Test
    void anAvailableMaterialWithoutAnActiveBindingIsNotAFeedbackTarget() {
        when(versions.find(VERSION, false)).thenReturn(Optional.of(availableVersion(VERSION)));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(
                List.of(), List.of(), List.of(), List.of()));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.resolve(new CoursePorts.Subject(ACTOR),
                        new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null),
                        List.of()));
        assertEquals("MATERIAL_NOT_PUBLIC", failure.code());
    }

    @Test
    void aSupersededOrWithdrawnVersionIsKnownButNotFeedbackable() {
        MaterialVersionEntity superseded = availableVersion(VERSION);
        superseded.supersede();
        when(versions.find(VERSION, false)).thenReturn(Optional.of(superseded));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.resolve(new CoursePorts.Subject(ACTOR),
                        new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null), List.of()));
        assertEquals(422, failure.statusCode());
        assertEquals("FEEDBACK_TARGET_NOT_FEEDBACKABLE", failure.code());
        verify(ports, never()).activeProjection(any(), any());
    }

    @Test
    void anUnknownVersionOrMissingActorIsNotVisible() {
        when(versions.find(VERSION, false)).thenReturn(Optional.empty());
        MaterialFailure missing = assertThrows(MaterialFailure.class,
                () -> service.resolve(new CoursePorts.Subject(ACTOR),
                        new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null), List.of()));
        assertEquals(404, missing.statusCode());

        MaterialFailure anonymous = assertThrows(MaterialFailure.class,
                () -> service.resolve(null,
                        new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null), List.of()));
        assertEquals(404, anonymous.statusCode());
    }

    @Test
    void existingFeedbackEvidenceStillResolvesCurrentMaintainerAfterTakedown() {
        MaterialVersionEntity offShelf = availableVersion(VERSION);
        offShelf.offShelf(NOW);
        when(versions.find(VERSION, false)).thenReturn(Optional.of(offShelf));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        when(accounts.eligibleMaintainer(ACTOR)).thenReturn(true);

        FeedbackPorts.Evidence evidence = service.resolve(new CoursePorts.Subject(ACTOR),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null),
                List.of(new FeedbackPorts.RelatedMaterial(MATERIAL, VERSION)));

        assertEquals(List.of(new FeedbackPorts.RelatedMaterial(MATERIAL, VERSION)),
                evidence.authorizedMaterials());
        assertEquals(List.of(ACTOR), evidence.currentMaintainerIds());
        verify(ports, never()).activeProjection(any(), any());
    }

    @Test
    void aMaintainerWhoIsNoLongerEligibleIsNotSuggested() {
        when(versions.find(VERSION, false)).thenReturn(Optional.of(availableVersion(VERSION)));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        when(ports.activeProjection(any(), any())).thenReturn(projectionWithBinding());
        when(accounts.eligibleMaintainer(ACTOR)).thenReturn(false);

        FeedbackPorts.Evidence evidence = service.resolve(new CoursePorts.Subject(ACTOR),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, VERSION, null, null), List.of());

        assertTrue(evidence.currentMaintainerIds().isEmpty());
    }

    @Test
    void revisionsAreSortedByMaterialAndOmitTheLatestCandidateWithoutAVisibleSummary() {
        UUID secondMaterial = UUID.fromString("00000000-0000-4000-8000-000000000007");
        UUID otherCandidate = UUID.fromString("00000000-0000-4000-8000-000000000008");
        MaterialVersionEntity candidate = new MaterialVersionEntity(VERSION, MATERIAL, 2, "v2", ACTOR, NOW);
        candidate.submit("fp", NOW);
        candidate.reject();
        MaterialVersionEntity oldAvailable = availableVersion(OLD_VERSION);
        when(feedbackRevisions.latest(FEEDBACK, MATERIAL)).thenReturn(Optional.of(
                new MaterialFeedbackRevisionEntity(VERSION, FEEDBACK, MATERIAL, 2)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(candidate));
        when(reviews.byVersion(VERSION)).thenReturn(Optional.of(review(MaterialReviewDecision.REJECTED,
                "请补充第三节内容")));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(oldAvailable));
        when(feedbackRevisions.latest(FEEDBACK, secondMaterial)).thenReturn(Optional.of(
                new MaterialFeedbackRevisionEntity(otherCandidate, FEEDBACK, secondMaterial, 1)));
        MaterialVersionEntity silentCandidate = new MaterialVersionEntity(otherCandidate, secondMaterial, 1, "v1",
                ACTOR, NOW);
        silentCandidate.submit("fp", NOW);
        when(versions.find(otherCandidate, false)).thenReturn(Optional.of(silentCandidate));
        when(reviews.byVersion(otherCandidate)).thenReturn(Optional.of(review(
                MaterialReviewDecision.REJECTED, null)));

        List<FeedbackPorts.MaterialRevision> result = service.studentVisibleRevisions(FEEDBACK,
                List.of(secondMaterial, MATERIAL, MATERIAL));

        assertEquals(1, result.size());
        FeedbackPorts.MaterialRevision revision = result.get(0);
        assertEquals(MATERIAL, revision.materialId());
        assertEquals(OLD_VERSION, revision.currentAvailableVersion().versionId());
        assertEquals(VERSION, revision.candidateVersion().versionId());
        assertEquals("REJECTED", revision.auditOutcome());
        assertEquals("请补充第三节内容", revision.visibleReasonSummary());
    }

    @Test
    void aFeedbackWithoutAnyMatchingRevisionReturnsAnEmptyList() {
        assertTrue(service.studentVisibleRevisions(FEEDBACK, List.of(MATERIAL)).isEmpty());
        assertTrue(service.studentVisibleRevisions(null, List.of(MATERIAL)).isEmpty());
        assertTrue(service.studentVisibleRevisions(FEEDBACK, List.of()).isEmpty());
    }

    @Test
    void anApprovedPendingCandidateKeepsTheCurrentAvailableVersion() {
        MaterialVersionEntity candidate = new MaterialVersionEntity(VERSION, MATERIAL, 2, "v2", ACTOR, NOW);
        candidate.submit("fp", NOW);
        candidate.approve("hash");
        MaterialVersionEntity current = availableVersion(OLD_VERSION);
        when(feedbackRevisions.latest(FEEDBACK, MATERIAL)).thenReturn(Optional.of(
                new MaterialFeedbackRevisionEntity(VERSION, FEEDBACK, MATERIAL, 1)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(candidate));
        when(reviews.byVersion(VERSION)).thenReturn(Optional.of(review(MaterialReviewDecision.APPROVED,
                "已按反馈修订")));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(current));
        when(versions.available(eq(MATERIAL), eq(false))).thenReturn(Optional.of(current));

        FeedbackPorts.MaterialRevision revision = service.studentVisibleRevisions(FEEDBACK, List.of(MATERIAL))
                .get(0);

        assertEquals(OLD_VERSION, revision.currentAvailableVersion().versionId());
        assertEquals(VERSION, revision.candidateVersion().versionId());
        assertEquals("APPROVED", revision.auditOutcome());
        assertEquals("v1", revision.currentAvailableVersion().versionNote());
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
    }

    private static MaterialVersionEntity availableVersion(UUID id) {
        MaterialVersionEntity version = new MaterialVersionEntity(id, MATERIAL, 1, "v1", ACTOR, NOW);
        version.submit("fp", NOW);
        version.approve("hash");
        version.activate(NOW);
        return version;
    }

    private static MaterialFileEntity confirmedFile() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(UUID.randomUUID(), 12, "checksum");
        return file;
    }

    private static CoursePorts.ActiveProjection projectionWithBinding() {
        return new CoursePorts.ActiveProjection(List.of(), List.of(new CoursePorts.Binding(UUID.randomUUID(),
                new CoursePorts.SectionContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()), MATERIAL)),
                List.of(), List.of());
    }

    private static MaterialReviewEntity review(MaterialReviewDecision decision, String visibleSummary) {
        return new MaterialReviewEntity(UUID.randomUUID(), VERSION, decision, "internal", visibleSummary, ACTOR,
                "ADMIN", NOW);
    }
}
