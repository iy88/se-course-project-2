package io.github.iy88.project2.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialReviewDecision;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionEntity;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialReviewEntity;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownEntity;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.upload.MaterialFileRequest;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialCreateRequestEntity;
import io.github.iy88.project2.material.version.MaterialCreateRequestRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Authoring, version, submission, withdrawal and management rules of the material slice. */
class MaterialVersionsTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID FEEDBACK = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialReviewRepository reviews = mock(MaterialReviewRepository.class);
    private final MaterialFeedbackRevisionRepository feedbackRevisions = mock(MaterialFeedbackRevisionRepository.class);
    private final MaterialTakedownRepository takedowns = mock(MaterialTakedownRepository.class);
    private final MaterialCreateRequestRepository createRequests = mock(MaterialCreateRequestRepository.class);
    private final MaterialUploads uploads = mock(MaterialUploads.class);
    private final MaterialExtractions extractions = mock(MaterialExtractions.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    private final FeedbackPorts.FeedbackScope scope = mock(FeedbackPorts.FeedbackScope.class);
    private MaterialVersions service;

    @BeforeEach
    void setup() {
        service = new MaterialVersions(materials, versions, files, reviews, feedbackRevisions, takedowns,
                createRequests, uploads, extractions, accounts, scope, 200, 500);
        when(materials.require(MATERIAL, false)).thenReturn(material());
        when(materials.require(MATERIAL, true)).thenReturn(material());
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, false)).thenReturn(version(MaterialVersionStatus.EDITING));
        when(versions.require(VERSION, true)).thenReturn(version(MaterialVersionStatus.EDITING));
        when(accounts.summary(any())).thenReturn(new MaterialViews.AccountSummary(ACTOR, "Teacher"));
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        when(uploads.issueForVersion(any(), any(), any(), any(), any())).thenReturn(issued());
        when(uploads.replace(any(), any(), any(), any(), any())).thenReturn(issued());
        when(uploads.reissue(any(), any(), any())).thenReturn(issued());
    }

    @Test
    void createValidatesTheNameAndCreatesBothRows() {
        MaterialFileRequest file = request();
        assertThrows(MaterialFailure.class, () -> service.create(ACTOR, false, " ", "v", file, null, NOW));
        assertThrows(MaterialFailure.class,
                () -> service.create(ACTOR, false, "x".repeat(201), "v", file, null, NOW));

        assertThrows(MaterialFailure.class,
                () -> service.create(ACTOR, false, "Notes", "x".repeat(501), file, null, NOW));
        assertThrows(MaterialFailure.class,
                () -> service.newVersion(ACTOR, false, MATERIAL, "x".repeat(501), file, NOW));

        MaterialViews.Created created = service.create(ACTOR, false, " Notes ", null, file, null, NOW);
        assertTrue(created.materialId() != null && created.versionId() != null);
        verify(materials).persist(any(MaterialEntity.class));
        verify(versions).persist(any(MaterialVersionEntity.class));
        verify(uploads).issueForVersion(any(), eq(file), any(), eq(ACTOR), eq(NOW));
        verify(createRequests, never()).persist(any());
    }

    @Test
    void createIsIdempotentForKeyAndReplaysTheExistingMaterial() {
        MaterialFileRequest file = request();
        UUID key = UUID.randomUUID();
        String digest = io.github.iy88.project2.material.extraction.MaterialExtractions.sha256(
                "Notes|v1|notes.pdf|application/pdf|12|SHA-256|abc");
        MaterialCreateRequestEntity same = new MaterialCreateRequestEntity(ACTOR, key, digest, MATERIAL, VERSION, NOW);
        when(createRequests.find(ACTOR, key)).thenReturn(Optional.of(same));
        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        assertEquals(VERSION, service.create(ACTOR, false, "Notes", "v1", file, key, NOW).versionId());
        verify(uploads).reissue(FILE, ACTOR, NOW);

        MaterialCreateRequestEntity other = new MaterialCreateRequestEntity(ACTOR, key, "different", MATERIAL,
                VERSION, NOW);
        when(createRequests.find(ACTOR, key)).thenReturn(Optional.of(other));
        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.create(ACTOR, false, "Notes", "v1", file, key, NOW));
        assertEquals("IDEMPOTENCY_CONFLICT", failure.code());
    }

    @Test
    void newVersionRejectsAnExistingEditableCandidateAndRequiresMaintainer() {
        when(versions.editing(MATERIAL)).thenReturn(Optional.of(version(MaterialVersionStatus.EDITING)));
        MaterialFailure editing = assertThrows(MaterialFailure.class,
                () -> service.newVersion(ACTOR, false, MATERIAL, "v2", request(), NOW));
        assertEquals("CANDIDATE_ALREADY_EXISTS", editing.code());

        MaterialFailure forbidden = assertThrows(MaterialFailure.class,
                () -> service.newVersion(OTHER, false, MATERIAL, "v2", request(), NOW));
        assertEquals("MATERIAL_NOT_MAINTAINED", forbidden.code());

        when(versions.editing(MATERIAL)).thenReturn(Optional.empty());
        when(versions.nextVersionNo(MATERIAL)).thenReturn(2);
        when(files.active(any(), anyBoolean())).thenReturn(Optional.empty());
        MaterialViews.VersionCreated created = service.newVersion(ACTOR, true, MATERIAL, null, request(), NOW);
        assertEquals(2, created.versionNo());
        assertEquals(MaterialVersionStatus.EDITING, created.status());
        verify(versions).persist(any(MaterialVersionEntity.class));
    }

    @Test
    void issueFileChoosesCreateReplaceOrCreateWhenNoActiveFileExists() {
        assertTrue(service.issueFile(ACTOR, false, VERSION, request(), null, NOW).uploadId() != null);
        verify(uploads).issueForVersion(any(), any(), any(), eq(ACTOR), eq(NOW));

        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        service.issueFile(ACTOR, false, VERSION, request(), FILE, NOW);
        verify(uploads, org.mockito.Mockito.times(2)).issueForVersion(any(), any(), any(), eq(ACTOR), eq(NOW));
        verify(uploads, never()).replace(any(), any(), any(), any(), any());

        when(files.active(VERSION, false)).thenReturn(Optional.of(confirmedFile()));
        service.issueFile(ACTOR, false, VERSION, request(), FILE, NOW);
        verify(uploads).replace(any(), any(), eq(FILE), eq(ACTOR), eq(NOW));
    }

    @Test
    void submitReplayComparesTheOriginalFeedbackBinding() {
        when(versions.require(VERSION, true)).thenReturn(version(MaterialVersionStatus.PENDING_REVIEW));
        when(feedbackRevisions.byCandidate(VERSION)).thenReturn(Optional.empty());
        assertEquals(MaterialVersionStatus.PENDING_REVIEW,
                service.submit(ACTOR, false, VERSION, null, NOW).status());

        MaterialFailure conflict = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, FEEDBACK, NOW));
        assertEquals("FEEDBACK_BINDING_CONFLICT", conflict.code());

        MaterialFeedbackRevisionEntity link = new MaterialFeedbackRevisionEntity(VERSION, FEEDBACK, MATERIAL, 1);
        when(feedbackRevisions.byCandidate(VERSION)).thenReturn(Optional.of(link));
        assertEquals(MaterialVersionStatus.PENDING_REVIEW,
                service.submit(ACTOR, false, VERSION, FEEDBACK, NOW).status());
        assertThrows(MaterialFailure.class, () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertThrows(MaterialFailure.class, () -> service.submit(ACTOR, false, VERSION, UUID.randomUUID(), NOW));
    }

    @Test
    void submitRejectsFrozenVersionsAndWrongCandidates() {
        when(versions.require(VERSION, true)).thenReturn(version(MaterialVersionStatus.AVAILABLE));
        MaterialFailure frozen = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("VERSION_FROZEN", frozen.code());

        when(versions.require(VERSION, true)).thenReturn(version(MaterialVersionStatus.EDITING));
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.PENDING_REVIEW)));
        MaterialFailure candidate = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("CANDIDATE_ALREADY_SUBMITTED", candidate.code());

        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.empty());
        when(files.active(VERSION, true)).thenReturn(Optional.empty());
        MaterialFailure noFile = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("NO_FILE", noFile.code());

        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, true)).thenReturn(Optional.of(issued));
        MaterialFailure notConfirmed = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("FILE_NOT_CONFIRMED", notConfirmed.code());
    }

    @Test
    void submitBindsFeedbackAndSchedulesExtractionOnlyWhenNeeded() {
        MaterialVersionEntity editing = version(MaterialVersionStatus.EDITING);
        MaterialFileEntity file = confirmedFile();
        when(versions.require(VERSION, true)).thenReturn(editing);
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.empty());
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(feedbackRevisions.byCandidate(VERSION)).thenReturn(Optional.empty());
        when(feedbackRevisions.nextSubmissionOrder(FEEDBACK, MATERIAL)).thenReturn(1);
        when(extractions.latest(VERSION)).thenReturn(null);
        when(scope.allowsMaterial(FEEDBACK, MATERIAL)).thenReturn(true);

        MaterialViews.Version submitted = service.submit(ACTOR, false, VERSION, FEEDBACK, NOW);
        assertEquals(MaterialVersionStatus.PENDING_REVIEW, submitted.status());
        verify(feedbackRevisions).persist(any(MaterialFeedbackRevisionEntity.class));
        verify(extractions).schedule(eq(editing), eq(file), any(), eq(NOW));

        MaterialVersionEntity second = version(MaterialVersionStatus.EDITING);
        when(versions.require(VERSION, true)).thenReturn(second);
        when(scope.allowsMaterial(FEEDBACK, MATERIAL)).thenReturn(false);
        assertEquals("FEEDBACK_MATERIAL_NOT_ASSOCIATED", assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, FEEDBACK, NOW)).code());

        MaterialFeedbackRevisionEntity other = new MaterialFeedbackRevisionEntity(VERSION, UUID.randomUUID(), MATERIAL,
                1);
        when(feedbackRevisions.byCandidate(VERSION)).thenReturn(Optional.of(other));
        when(scope.allowsMaterial(FEEDBACK, MATERIAL)).thenReturn(true);
        assertEquals("FEEDBACK_BINDING_CONFLICT", assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, FEEDBACK, NOW)).code());
    }

    @Test
    void submitSkipsExtractionWhenTheLatestAttemptMatchesAndUsesTheFreezeFingerprint() {
        MaterialVersionEntity editing = version(MaterialVersionStatus.EDITING);
        MaterialFileEntity file = confirmedFile();
        String fingerprint = io.github.iy88.project2.material.extraction.MaterialExtractions.fingerprint(file);
        MaterialExtractionEntity ready = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                fingerprint, 0, NOW);
        when(versions.require(VERSION, true)).thenReturn(editing);
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractions.latest(VERSION)).thenReturn(ready);

        service.submit(ACTOR, true, VERSION, null, NOW);

        verify(extractions, never()).schedule(any(), any(), any(), any());
        assertEquals(fingerprint, editing.fileSetFingerprint());
    }

    @Test
    void withdrawHandlesAllCandidateStates() {
        MaterialVersionEntity withdrawn = version(MaterialVersionStatus.WITHDRAWN);
        when(versions.require(VERSION, true)).thenReturn(withdrawn);
        assertEquals(MaterialVersionStatus.WITHDRAWN, service.withdraw(ACTOR, true, VERSION, "r", NOW).status());

        MaterialVersionEntity candidate = version(MaterialVersionStatus.PENDING_REVIEW);
        when(versions.require(VERSION, true)).thenReturn(candidate);
        assertEquals(MaterialVersionStatus.WITHDRAWN,
                service.withdraw(ACTOR, true, VERSION, "reason", NOW).status());
        assertEquals("reason", candidate.withdrawReason());

        MaterialVersionEntity frozen = version(MaterialVersionStatus.AVAILABLE);
        when(versions.require(VERSION, true)).thenReturn(frozen);
        assertEquals("REVIEW_ALREADY_DECIDED", assertThrows(MaterialFailure.class,
                () -> service.withdraw(ACTOR, true, VERSION, "r", NOW)).code());
    }

    @Test
    void jointReservedCandidateRejectsStandaloneSubmitAndWithdraw() {
        MaterialVersionEntity joint = version(MaterialVersionStatus.EDITING);
        joint.submitForJoint("fp", UUID.randomUUID(), NOW);
        when(versions.require(VERSION, true)).thenReturn(joint);
        MaterialFailure submitFailure = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("CANDIDATE_RESERVED_BY_JOINT_REVIEW", submitFailure.code());
        MaterialFailure withdrawFailure = assertThrows(MaterialFailure.class,
                () -> service.withdraw(ACTOR, false, VERSION, "reason", NOW));
        assertEquals("CANDIDATE_RESERVED_BY_JOINT_REVIEW", withdrawFailure.code());
    }

    @Test
    void managementProjectsReviewsTakedownAndVersions() {
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        MaterialReviewEntity review = new MaterialReviewEntity(UUID.randomUUID(), VERSION,
                MaterialReviewDecision.APPROVED, "ok", "visible", ACTOR, "ADMIN", NOW);
        MaterialTakedownEntity takedown = new MaterialTakedownEntity(UUID.randomUUID(), MATERIAL, VERSION, ACTOR,
                "reason", NOW);
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version));
        when(reviews.byVersion(VERSION)).thenReturn(Optional.of(review));
        when(takedowns.open(MATERIAL)).thenReturn(Optional.of(takedown));
        MaterialViews.Management management = service.management(ACTOR, false, MATERIAL);
        assertEquals(VERSION, management.currentAvailableVersionId());
        assertEquals("APPROVE", management.versions().getFirst().review().decision());
        assertEquals(takedown.id(), management.openTakedownRequest().requestId());

        when(reviews.byVersion(VERSION)).thenReturn(Optional.empty());
        when(takedowns.open(MATERIAL)).thenReturn(Optional.empty());
        assertTrue(service.management(ADMIN(), true, MATERIAL).openTakedownRequest() == null);
        when(reviews.byVersion(VERSION)).thenReturn(Optional.of(new MaterialReviewEntity(UUID.randomUUID(), VERSION,
                MaterialReviewDecision.REJECTED, "no", null, ACTOR, "ADMIN", NOW)));
        assertEquals("REJECT", service.management(ACTOR, false, MATERIAL).versions().getFirst().review().decision());
    }

    @Test
    void viewPreviewAndExtractionFollowMaintainerRules() {
        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        MaterialViews.Version view = service.view(ACTOR, false, VERSION);
        assertFalse(view.canSubmit());
        assertTrue(view.submitBlockers().stream().anyMatch(blocker -> "NO_FILE".equals(blocker.code())));
        when(uploads.previewUrl(VERSION, FILE, NOW)).thenReturn("url");
        assertEquals("url", service.preview(ACTOR, false, VERSION, FILE, NOW));
        verify(uploads).previewUrl(VERSION, FILE, NOW);

        when(extractions.view(VERSION)).thenReturn(new MaterialViews.Extraction(VERSION,
                MaterialExtractionState.WAITING, null, 0, null, null, 0, 0, List.of()));
        assertEquals(VERSION, service.extraction(ACTOR, false, MATERIAL, VERSION).versionId());
        assertEquals(VERSION, service.extractionFor(VERSION).versionId());
        assertEquals("MATERIAL_VERSION_NOT_FOUND", assertThrows(MaterialFailure.class,
                () -> service.extraction(ACTOR, false, UUID.randomUUID(), VERSION)).code());
        service.retryExtraction(ACTOR, false, VERSION, FILE, NOW);
        verify(extractions).retry(VERSION, FILE, NOW);

        CoursePorts ports = mock(CoursePorts.class);
        var draft = new CoursePorts.DraftAccessContext(UUID.randomUUID(), UUID.randomUUID(), 3);
        service.requireDraft(ACTOR, false, draft, ports);
        verify(ports).requireDraftAccess(new CoursePorts.Subject(ACTOR), draft);
    }

    @Test
    void versionViewReportsEachSubmitBlockerAndStaticHelpersDescribeStates() {
        MaterialVersionEntity editing = version(MaterialVersionStatus.EDITING);
        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        MaterialViews.Version notConfirmed = service.versionView(editing);
        assertEquals("FILE_NOT_CONFIRMED", notConfirmed.submitBlockers().getFirst().code());

        MaterialVersionEntity pending = version(MaterialVersionStatus.PENDING_REVIEW);
        MaterialViews.Version candidate = service.versionView(pending);
        assertTrue(candidate.submitBlockers().stream()
                .anyMatch(blocker -> "CANDIDATE_ALREADY_SUBMITTED".equals(blocker.code())));
        MaterialVersionEntity available = version(MaterialVersionStatus.AVAILABLE);
        assertTrue(service.versionView(available).submitBlockers().stream()
                .anyMatch(blocker -> "VERSION_FROZEN".equals(blocker.code())));
        assertTrue(MaterialVersions.eligibleForReview(pending));
        assertFalse(MaterialVersions.eligibleForReview(editing));
        assertTrue(MaterialVersions.extractionReady(new MaterialViews.File(FILE, "a.pdf", "application/pdf", 12,
                MaterialUploadState.CONFIRMED, MaterialExtractionState.READY)));
        assertFalse(MaterialVersions.extractionReady(null));
    }

    private static UUID ADMIN() {
        return UUID.fromString("00000000-0000-4000-8000-000000000099");
    }

    private static MaterialFileRequest request() {
        return new MaterialFileRequest("notes.pdf", "application/pdf", 12, "SHA-256", "abc");
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        if (status == MaterialVersionStatus.PENDING_REVIEW) {
            version.submit("fp", NOW);
        } else if (status == MaterialVersionStatus.AVAILABLE) {
            version.submit("fp", NOW);
            version.approve("hash");
            version.activate(NOW);
        } else if (status == MaterialVersionStatus.WITHDRAWN) {
            version.withdraw("reason", NOW);
        }
        return version;
    }

    private static MaterialFileEntity confirmedFile() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(UUID.randomUUID(), 12, "abc");
        return file;
    }

    private static MaterialUploads.Issued issued() {
        UUID uploadId = UUID.randomUUID();
        return new MaterialUploads.Issued(new MaterialViews.UploadTicket(FILE, "notes.pdf", uploadId, "https://put",
                Map.of(), NOW), uploadId, FILE);
    }
}
