package io.github.iy88.project2.material.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.upload.MaterialUploads;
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
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

/** Authorized material opening, revalidation before commit and zero-count previews. */
class MaterialAccessTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final UUID REFERENCE = UUID.fromString("00000000-0000-4000-8000-000000000009");
    private static final String SIGNED = "https://bucket.example/signed";
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialOpenFactRepository facts = mock(MaterialOpenFactRepository.class);
    private final MaterialOpenFeedHeadRepository feedHead = mock(MaterialOpenFeedHeadRepository.class);
    private final MaterialUploads uploads = mock(MaterialUploads.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private final TrackingTransactions transactions = new TrackingTransactions();
    private final MaterialOpenProjectionOutbox projectionOutbox = mock(MaterialOpenProjectionOutbox.class);
    private MaterialAccess access;

    @BeforeEach
    void setup() {
        access = new MaterialAccess(materials, versions, files, facts, feedHead, uploads, ports, transactions,
                projectionOutbox);
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(materials.find(MATERIAL, true)).thenReturn(Optional.of(material()));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version()));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(version()));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(versions.find(VERSION, true)).thenReturn(Optional.of(version()));
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version()));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file()));
        when(ports.activeProjection(any(), any())).thenReturn(projection());
        when(uploads.objectKey(OBJECT)).thenReturn("object-key");
        when(uploads.signObject("object-key", NOW)).thenReturn(SIGNED);
        when(uploads.signConfirmed(OBJECT, NOW)).thenReturn(SIGNED);
        when(facts.byActorAndVisit(eq(ACTOR), any(), eq(true))).thenReturn(Optional.empty());
        MaterialOpenFeedHeadEntity head = mock(MaterialOpenFeedHeadEntity.class);
        when(head.nextSeq()).thenReturn(7L);
        when(feedHead.lock()).thenReturn(head);
    }

    @Test
    void aVerifiedCourseSourceRecordsTheAuthoritativeContext() {
        String url = access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "COURSE_PAGE", COURSE,
                null, null, NOW);

        assertEquals(SIGNED, url);
        ArgumentCaptor<MaterialOpenFactEntity> captor = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(captor.capture());
        MaterialOpenFactEntity fact = captor.getValue();
        assertEquals("COURSE_PAGE", fact.source());
        assertEquals(COURSE, fact.courseId());
        assertEquals(CONTENT, fact.contentId());
        assertNull(fact.sectionId());
        assertEquals(7L, fact.feedSeq());
        verify(projectionOutbox).record(fact.eventId(), NOW);
        assertEquals(2, transactions.started);
        assertEquals(0, transactions.active);
    }

    @Test
    void aSectionSourceRequiresTheMatchingSection() {
        access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "SECTION_PAGE", COURSE, SECTION, null, NOW);

        ArgumentCaptor<MaterialOpenFactEntity> captor = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(captor.capture());
        assertEquals("SECTION_PAGE", captor.getValue().source());
        assertEquals(SECTION, captor.getValue().sectionId());
    }

    @Test
    void anUnverifiableSourceFallsBackToADirectLinkWithoutContext() {
        access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "SECTION_PAGE", UUID.randomUUID(), SECTION,
                null, NOW);

        ArgumentCaptor<MaterialOpenFactEntity> captor = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(captor.capture());
        assertEquals("DIRECT_LINK", captor.getValue().source());
        assertNull(captor.getValue().courseId());
        assertNull(captor.getValue().contentId());
        assertNull(captor.getValue().sectionId());
    }

    @Test
    void aReferenceOpenValidatesTheStalePageContentIdAndRecordsTheReferenceContext() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());

        access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW);

        ArgumentCaptor<CoursePorts.SectionContext> context =
                ArgumentCaptor.forClass(CoursePorts.SectionContext.class);
        verify(ports, org.mockito.Mockito.times(2)).resolveReference(any(), context.capture(), eq(REFERENCE));
        assertEquals(CONTENT, context.getValue().contentId());
        ArgumentCaptor<MaterialOpenFactEntity> fact = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(fact.capture());
        assertEquals("REFERENCE", fact.getValue().source());
        assertEquals(COURSE, fact.getValue().courseId());
        assertEquals(CONTENT, fact.getValue().contentId());
        assertEquals(SECTION, fact.getValue().sectionId());
    }

    @Test
    void aPinnedReferenceOpenUsesTheDisplayedVersion() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());

        String url = access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE,
                VERSION, null, NOW);

        assertEquals(SIGNED, url);
        verify(uploads).signObject("object-key", NOW);
        ArgumentCaptor<MaterialOpenFactEntity> fact = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(fact.capture());
        assertEquals(VERSION, fact.getValue().materialVersionId());
        assertEquals(FILE, fact.getValue().fileId());
    }

    @Test
    void aPinnedReferenceOpenRejectsAStaleDisplayedVersionWithoutSigningOrRecording() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());
        UUID upgradedVersion = UUID.randomUUID();
        UUID upgradedFile = UUID.randomUUID();
        MaterialVersionEntity v2 = version(upgradedVersion, MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity v2File = new MaterialFileEntity(upgradedFile, upgradedVersion, UUID.randomUUID(),
                "notes-v2.pdf", "application/pdf", 12, NOW);
        v2File.confirm(UUID.randomUUID(), 12, "checksum-v2");
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
        when(versions.find(VERSION, true)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(v2));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(v2));
        when(files.active(upgradedVersion, false)).thenReturn(Optional.of(v2File));
        when(files.active(upgradedVersion, true)).thenReturn(Optional.of(v2File));

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, VERSION, null, NOW));

        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
        verify(uploads, never()).signObject(any(), any());
        verify(facts, never()).persist(any());
    }

    @Test
    void aPinnedReferenceOpenRejectsAnUpgradeCommittedDuringSigningWithoutSigningAnotherVersion() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());
        when(uploads.signObject("object-key", NOW)).thenAnswer(invocation -> {
            MaterialVersionEntity v2 = version(UUID.randomUUID(), MaterialVersionStatus.AVAILABLE);
            when(versions.find(VERSION, true)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
            when(versions.available(MATERIAL, true)).thenReturn(Optional.of(v2));
            return SIGNED;
        });

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, VERSION, null, NOW));

        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
        verify(uploads).signObject("object-key", NOW);
        verify(facts, never()).persist(any());
    }

    @Test
    void aReferenceOpenRejectsAStaleContentVersion() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenThrow(
                new IllegalArgumentException("stale content"));

        assertThrows(IllegalArgumentException.class,
                () -> access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE,
                        null, null, NOW));
        verify(facts, never()).persist(any());
    }

    @Test
    void theSecondCheckAfterTheFeedLockReusesAFactCommittedByAConcurrentOpen() {
        MaterialOpenFactEntity existing = factWithDigest(
                io.github.iy88.project2.material.extraction.MaterialExtractions.sha256(
                        MATERIAL + ":" + VERSION + ":" + FILE + ":DIRECT_LINK:null:null:null"));
        when(facts.byActorAndVisit(eq(ACTOR), any(), eq(true)))
                .thenReturn(Optional.empty(), Optional.of(existing));
        UUID visit = UUID.randomUUID();

        access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "DIRECT_LINK", null, null, visit, NOW);

        verify(feedHead).lock();
        verify(facts, never()).persist(any());
        verify(projectionOutbox, never()).record(any(), any());
    }

    @Test
    void materialMaintainerCanStillPreviewAnUnpublishedFileWithoutRecordingAFact() {
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(version(MaterialVersionStatus.EDITING)));
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference());

        String url = access.previewDraftReference(ACTOR, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW);

        assertEquals(SIGNED, url);
        verify(facts, never()).persist(any());
        verify(feedHead, never()).lock();
        verify(projectionOutbox, never()).record(any(), any());
        verify(uploads).signConfirmed(OBJECT, NOW);
    }

    @Test
    void previewStillRequiresTheCurrentDraftAndTheExactConfirmedOriginal() {
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference());
        MaterialFileEntity unconfirmed = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(unconfirmed));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> access.previewDraftReference(ACTOR, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW));
        assertEquals("FILE_NOT_CONFIRMED", failure.code());
        verify(uploads, never()).signConfirmed(any(), any());
    }

    @Test
    void previewRejectsAnOldLogicalFile() {
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(
                new CoursePorts.SectionReference(reference().binding(), FILE, CoursePorts.DisplayMode.PDF));
        assertEquals("MATERIAL_FILE_NOT_FOUND", failureCode(() -> access.previewDraftReference(ACTOR, false, COURSE,
                CONTENT, 3, SECTION, REFERENCE, NOW)));
    }

    @Test
    void collaboratorPreviewsOnlyThePublicFileEvenWhenANewerDraftExists() {
        UUID other = UUID.randomUUID();
        when(ports.resolveDraftReference(new CoursePorts.Subject(other),
                new CoursePorts.DraftAccessContext(COURSE, CONTENT, 3), SECTION, REFERENCE)).thenReturn(reference());
        when(versions.byMaterial(MATERIAL)).thenReturn(List.of(
                version(UUID.randomUUID(), MaterialVersionStatus.EDITING), version()));

        assertEquals(SIGNED, access.previewDraftReference(other, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW));
        verify(versions, never()).byMaterial(any());
        verify(uploads).signConfirmed(OBJECT, NOW);
        verify(facts, never()).persist(any());
    }

    @Test
    void collaboratorCannotPreviewPrivateWithdrawnOrUnboundMaterial() {
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference());
        UUID other = UUID.randomUUID();
        org.junit.jupiter.api.function.Executable preview = () ->
                access.previewDraftReference(other, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(preview));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.OFF_SHELF)));
        assertEquals("MATERIAL_OFF_SHELF", failureCode(preview));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version()));
        when(ports.activeProjection(any(), any())).thenReturn(
                new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(preview));
        verify(uploads, never()).signConfirmed(any(), any());
    }

    @Test
    void openRejectsMissingAndIneligibleVersionsAndFiles() {
        when(materials.find(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
        verify(facts, never()).persist(any());

        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
        when(versions.find(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, null, "DIRECT_LINK", null, null, null, NOW)));

        MaterialVersionEntity other = new MaterialVersionEntity(VERSION, UUID.randomUUID(), 1, "v1", ACTOR, NOW);
        when(versions.find(VERSION, false)).thenReturn(Optional.of(other));
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, null, "DIRECT_LINK", null, null, null, NOW)));

        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT,
                MATERIAL, VERSION, null, "DIRECT_LINK", null, null, null, NOW)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.OFF_SHELF)));
        assertEquals("MATERIAL_OFF_SHELF", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, null, "DIRECT_LINK", null, null, null, NOW)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.EDITING)));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, null, "DIRECT_LINK", null, null, null, NOW)));

        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));
        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, UUID.randomUUID(), "DIRECT_LINK", null, null, null, NOW)));

        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(), List.of(),
                List.of(), List.of()));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
    }

    @Test
    void referenceOpenUsesTheUpgradedVersionWithoutChangingTheReference() {
        UUID upgradedVersion = UUID.randomUUID();
        UUID upgradedFile = UUID.randomUUID();
        UUID upgradedObject = UUID.randomUUID();
        MaterialVersionEntity v2 = new MaterialVersionEntity(upgradedVersion, MATERIAL, 2, "v2", ACTOR, NOW);
        v2.submit("fp2", NOW);
        v2.approve("hash");
        v2.activate(NOW);
        MaterialFileEntity v2File = new MaterialFileEntity(upgradedFile, upgradedVersion, UUID.randomUUID(),
                "notes-v2.pdf", "application/pdf", 12, NOW);
        v2File.confirm(upgradedObject, 12, "checksum-v2");
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(v2));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(v2));
        when(files.active(upgradedVersion, false)).thenReturn(Optional.of(v2File));
        when(files.active(upgradedVersion, true)).thenReturn(Optional.of(v2File));
        when(uploads.objectKey(upgradedObject)).thenReturn("v2-key");
        when(uploads.signObject("v2-key", NOW)).thenReturn("https://bucket.example/v2");

        String url = access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW);

        assertEquals("https://bucket.example/v2", url);
        ArgumentCaptor<MaterialOpenFactEntity> fact = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(fact.capture());
        assertEquals(upgradedVersion, fact.getValue().materialVersionId());
        assertEquals(upgradedFile, fact.getValue().fileId());
    }

    @Test
    void referenceOpenStillRejectsUnavailableIncompatibleAndOldLogicalFile() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(
                new CoursePorts.SectionReference(reference().binding(), FILE, CoursePorts.DisplayMode.PDF));
        assertEquals("MATERIAL_FILE_NOT_FOUND", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW)));
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());

        when(materials.find(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT, COURSE,
                CONTENT, SECTION, REFERENCE, null, null, NOW)));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));

        when(files.active(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW)));
        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(issued));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW)));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));

        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(new CoursePorts.SectionReference(
                reference().binding(), MATERIAL, CoursePorts.DisplayMode.IMAGE));
        assertEquals("MATERIAL_NOT_OPENABLE", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW)));
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(new CoursePorts.SectionReference(
                reference().binding(), MATERIAL, CoursePorts.DisplayMode.DOWNLOAD));
        when(uploads.signDownload("object-key", "notes.pdf", NOW)).thenReturn(SIGNED);
        assertEquals(SIGNED, access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE,
                null, null, NOW));
        verify(uploads).signDownload("object-key", "notes.pdf", NOW);
    }

    @Test
    void aWithdrawOrUpgradeCommittedDuringSigningRejectsTheOldOpenWithoutAFact() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());
        assertEquals(0, transactions.active);
        when(uploads.signObject("object-key", NOW)).thenAnswer(invocation -> {
            assertEquals(0, transactions.active);
            when(versions.available(MATERIAL, true)).thenReturn(Optional.of(
                    version(MaterialVersionStatus.OFF_SHELF)));
            return SIGNED;
        });

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW));

        assertEquals("MATERIAL_OFF_SHELF", failure.code());
        verify(facts, never()).persist(any());
        assertEquals(0, transactions.active);
        assertEquals(2, transactions.started);
    }

    @Test
    void anUpgradeCommittedDuringSigningRejectsTheOldVersionOpenWithoutAFact() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference());
        when(uploads.signObject("object-key", NOW)).thenAnswer(invocation -> {
            MaterialVersionEntity v2 = new MaterialVersionEntity(UUID.randomUUID(), MATERIAL, 2, "v2", ACTOR, NOW);
            v2.submit("fp2", NOW);
            v2.approve("hash");
            v2.activate(NOW);
            when(versions.available(MATERIAL, true)).thenReturn(Optional.of(v2));
            MaterialFileEntity v2File = new MaterialFileEntity(UUID.randomUUID(), v2.id(), UUID.randomUUID(),
                    "v2.pdf", "application/pdf", 12, NOW);
            v2File.confirm(UUID.randomUUID(), 12, "checksum-v2");
            when(files.active(v2.id(), true)).thenReturn(Optional.of(v2File));
            return SIGNED;
        });

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW));

        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
        verify(facts, never()).persist(any());
    }


    @Test
    void replayingTheSameVisitTargetDoesNotRecordASecondFact() {
        UUID visitId = UUID.randomUUID();
        String digest = io.github.iy88.project2.material.extraction.MaterialExtractions.sha256(
                MATERIAL + ":" + VERSION + ":" + FILE + ":DIRECT_LINK:null:null:null");
        when(facts.byActorAndVisit(ACTOR, visitId, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visitId, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "DIRECT_LINK",
                null, null, null, 1, digest)));

        assertEquals(SIGNED, access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "DIRECT_LINK", null,
                null, visitId, NOW));
        verify(facts, never()).persist(any());
        verify(projectionOutbox, never()).record(any(), any());
    }

    @Test
    void aVisitThatAlreadyOpenedAnotherTargetIsRejected() {
        UUID visitId = UUID.randomUUID();
        when(facts.byActorAndVisit(ACTOR, visitId, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visitId, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "DIRECT_LINK",
                null, null, null, 1, io.github.iy88.project2.material.extraction.MaterialExtractions.sha256(
                        "another-target"))));

        assertEquals("VISIT_TARGET_CONFLICT", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT,
                MATERIAL, null, null, "DIRECT_LINK", null, null, visitId, NOW)));
    }

    @Test
    void citationOpenUsesTheMatchedSectionWhenACourseHasSeveralBindings() {
        UUID secondSection = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        UUID secondContent = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                        new CoursePorts.Binding(UUID.randomUUID(),
                                new CoursePorts.SectionContext(COURSE, secondContent, secondSection), MATERIAL)),
                List.of(), List.of()));
        when(uploads.signObject("object-key", NOW)).thenAnswer(invocation -> {
            assertEquals(0, transactions.active);
            return SIGNED;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            assertEquals(1, transactions.active);
            return null;
        }).when(facts).persist(any());
        UUID visit = UUID.randomUUID();

        String url = access.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE,
                secondSection, visit, NOW);

        assertEquals(SIGNED, url);
        ArgumentCaptor<MaterialOpenFactEntity> captor = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(captor.capture());
        MaterialOpenFactEntity fact = captor.getValue();
        assertEquals("REFERENCE", fact.source());
        assertEquals(COURSE, fact.courseId());
        assertEquals(secondContent, fact.contentId());
        assertEquals(secondSection, fact.sectionId());
        assertEquals(VERSION, fact.materialVersionId());
        assertEquals(FILE, fact.fileId());
        verify(projectionOutbox).record(fact.eventId(), NOW);
        assertEquals(2, transactions.started);
        assertEquals(0, transactions.active);
    }

    @Test
    void citationOpenReplaysSameVisitAndRejectsDifferentTargetWithoutSecondFact() {
        UUID visit = UUID.randomUUID();
        String digest = io.github.iy88.project2.material.extraction.MaterialExtractions.sha256(
                MATERIAL + ":" + VERSION + ":" + FILE + ":REFERENCE:" + COURSE + ":" + CONTENT + ":" + SECTION);
        when(facts.byActorAndVisit(ACTOR, visit, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visit, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "REFERENCE",
                COURSE, CONTENT, SECTION, 1, digest)));
        assertEquals(SIGNED, access.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE,
                SECTION, visit, NOW));
        verify(facts, never()).persist(any());
        verify(projectionOutbox, never()).record(any(), any());

        when(facts.byActorAndVisit(ACTOR, visit, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visit, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "REFERENCE",
                COURSE, CONTENT, SECTION, 1, "different-target-digest")));
        assertEquals("VISIT_TARGET_CONFLICT", failureCode(() -> access.openCitation(ACTOR, AccessLevel.STUDENT,
                MATERIAL, VERSION, FILE, COURSE, SECTION, visit, NOW)));
        verify(facts, never()).persist(any());
        verify(projectionOutbox, never()).record(any(), any());
        assertEquals(0, transactions.active);
    }

    @Test
    void citationOpenFailureOrExactIdentityMismatchRecordsNothing() {
        when(uploads.signObject("object-key", NOW))
                .thenThrow(MaterialFailure.unavailable("signing unavailable"));
        assertThrows(MaterialFailure.class, () -> access.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL,
                VERSION, FILE, COURSE, SECTION, UUID.randomUUID(), NOW));
        verify(facts, never()).persist(any());
        verify(projectionOutbox, never()).record(any(), any());
        assertEquals(0, transactions.active);
        assertEquals(1, transactions.started);

        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.openCitation(ACTOR, AccessLevel.STUDENT,
                MATERIAL, null, FILE, COURSE, SECTION, UUID.randomUUID(), NOW)));
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.openCitation(ACTOR, AccessLevel.STUDENT,
                MATERIAL, VERSION, null, COURSE, SECTION, UUID.randomUUID(), NOW)));
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.openCitation(ACTOR, AccessLevel.STUDENT,
                MATERIAL, VERSION, UUID.randomUUID(), COURSE, SECTION, UUID.randomUUID(), NOW)));
        verify(facts, never()).persist(any());
    }

    @Test
    void citationOpenPinsTheHistoricalVersionAndRejectsSupersededWithoutSigning() {
        UUID v2Id = UUID.randomUUID();
        MaterialVersionEntity v2 = version(v2Id, MaterialVersionStatus.AVAILABLE);
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(v2));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(v2));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));
        when(versions.find(VERSION, true)).thenReturn(Optional.of(version(MaterialVersionStatus.AVAILABLE)));

        assertEquals(SIGNED, access.openCitation(ACTOR, AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE,
                SECTION, UUID.randomUUID(), NOW));
        ArgumentCaptor<MaterialOpenFactEntity> fact = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(fact.capture());
        assertEquals(VERSION, fact.getValue().materialVersionId());
        assertEquals(FILE, fact.getValue().fileId());

        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
        when(versions.find(VERSION, true)).thenReturn(Optional.of(version(MaterialVersionStatus.SUPERSEDED)));
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failureCode(() -> access.openCitation(ACTOR,
                AccessLevel.STUDENT, MATERIAL, VERSION, FILE, COURSE, SECTION, UUID.randomUUID(), NOW)));
        verify(facts, org.mockito.Mockito.times(1)).persist(any());
    }

    private static String failureCode(org.junit.jupiter.api.function.Executable executable) {
        return assertThrows(MaterialFailure.class, executable).code();
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        return version(VERSION, status);
    }

    private static MaterialVersionEntity version(UUID id, MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(id, MATERIAL, 1, "v1", ACTOR, NOW);
        if (status == MaterialVersionStatus.EDITING) {
            return version;
        }
        version.submit("fp", NOW);
        if (status == MaterialVersionStatus.AVAILABLE || status == MaterialVersionStatus.SUPERSEDED
                || status == MaterialVersionStatus.OFF_SHELF) {
            version.approve("hash");
            version.activate(NOW);
        }
        if (status == MaterialVersionStatus.SUPERSEDED) {
            version.supersede();
        }
        if (status == MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        return version;
    }

    private static CoursePorts.SectionReference reference() {
        return new CoursePorts.SectionReference(new CoursePorts.Binding(UUID.randomUUID(),
                new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL), MATERIAL,
                CoursePorts.DisplayMode.PDF);
    }

    private static CoursePorts.ActiveProjection projection() {
        return new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL)),
                List.of(), List.of());
    }

    private static MaterialEntity material() {
        return new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
    }

    private static MaterialVersionEntity version() {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        version.submit("fp", NOW);
        version.approve("hash");
        version.activate(NOW);
        return version;
    }

    private static MaterialFileEntity file() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        return file;
    }

    private static MaterialOpenFactEntity factWithDigest(String digest) {
        return new MaterialOpenFactEntity(UUID.randomUUID(), UUID.randomUUID(), ACTOR, "STUDENT", true, NOW,
                MATERIAL, VERSION, FILE, "DIRECT_LINK", null, null, null, 1, digest);
    }

    private static final class TrackingTransactions implements PlatformTransactionManager {
        private int active;
        private int started;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            active++;
            started++;
            return mock(TransactionStatus.class);
        }

        @Override
        public void commit(TransactionStatus status) {
            active--;
        }

        @Override
        public void rollback(TransactionStatus status) {
            active--;
        }
    }
}
