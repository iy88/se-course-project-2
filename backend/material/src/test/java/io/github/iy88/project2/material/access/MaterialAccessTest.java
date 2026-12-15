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
import org.springframework.beans.factory.ObjectProvider;

/** Authorized material opening, verified context recording and zero-count previews. */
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
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialOpenFactRepository facts = mock(MaterialOpenFactRepository.class);
    private final MaterialOpenFeedHeadRepository feedHead = mock(MaterialOpenFeedHeadRepository.class);
    private final MaterialUploads uploads = mock(MaterialUploads.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<CoursePorts> courses = mock(ObjectProvider.class);
    private final CoursePorts ports = mock(CoursePorts.class);
    private MaterialAccess access;

    @BeforeEach
    void setup() {
        access = new MaterialAccess(materials, versions, files, facts, feedHead, uploads, courses);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version()));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version()));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file()));
        when(ports.activeProjection(any(), any())).thenReturn(projection());
        when(uploads.signConfirmed(OBJECT, NOW)).thenReturn("https://bucket.example/signed");
        when(facts.byActorAndVisit(eq(ACTOR), any(), eq(true))).thenReturn(Optional.empty());
        MaterialOpenFeedHeadEntity head = mock(MaterialOpenFeedHeadEntity.class);
        when(head.nextSeq()).thenReturn(7L);
        when(feedHead.lock()).thenReturn(head);
    }

    @Test
    void aVerifiedCourseSourceRecordsTheAuthoritativeContext() {
        String url = access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "COURSE_PAGE", COURSE,
                null, null, NOW);

        assertEquals("https://bucket.example/signed", url);
        ArgumentCaptor<MaterialOpenFactEntity> captor = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(captor.capture());
        MaterialOpenFactEntity fact = captor.getValue();
        assertEquals("COURSE_PAGE", fact.source());
        assertEquals(COURSE, fact.courseId());
        assertEquals(CONTENT, fact.contentId());
        assertNull(fact.sectionId());
        assertEquals(7L, fact.feedSeq());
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
        CoursePorts.SectionReference reference = new CoursePorts.SectionReference(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                FILE, CoursePorts.DisplayMode.PDF);
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(reference);
        when(files.require(FILE, false)).thenReturn(file());

        access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, NOW);

        ArgumentCaptor<CoursePorts.SectionContext> context =
                ArgumentCaptor.forClass(CoursePorts.SectionContext.class);
        verify(ports).resolveReference(any(), context.capture(), eq(REFERENCE));
        assertEquals(CONTENT, context.getValue().contentId());
        ArgumentCaptor<MaterialOpenFactEntity> fact = ArgumentCaptor.forClass(MaterialOpenFactEntity.class);
        verify(facts).persist(fact.capture());
        assertEquals("REFERENCE", fact.getValue().source());
        assertEquals(COURSE, fact.getValue().courseId());
        assertEquals(CONTENT, fact.getValue().contentId());
        assertEquals(SECTION, fact.getValue().sectionId());
    }

    @Test
    void aReferenceOpenRejectsAStaleContentVersion() {
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenThrow(
                new IllegalArgumentException("stale content"));

        assertThrows(IllegalArgumentException.class,
                () -> access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE,
                        null, NOW));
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
    }

    @Test
    void draftPreviewReturnsASignatureWithoutRecordingAFact() {
        CoursePorts.SectionReference reference = new CoursePorts.SectionReference(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                FILE, CoursePorts.DisplayMode.PDF);
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference);
        when(files.require(FILE, false)).thenReturn(file());

        String url = access.previewDraftReference(ACTOR, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW);

        assertEquals("https://bucket.example/signed", url);
        verify(facts, never()).persist(any());
        verify(feedHead, never()).lock();
        verify(uploads).signConfirmed(OBJECT, NOW);
    }

    @Test
    void previewStillRequiresTheCurrentDraftAndTheExactConfirmedOriginal() {
        CoursePorts.SectionReference reference = new CoursePorts.SectionReference(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                FILE, CoursePorts.DisplayMode.PDF);
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference);
        MaterialFileEntity unconfirmed = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        when(files.require(FILE, false)).thenReturn(unconfirmed);

        var failure = assertThrows(io.github.iy88.project2.material.kernel.MaterialFailure.class,
                () -> access.previewDraftReference(ACTOR, false, COURSE, CONTENT, 3, SECTION, REFERENCE, NOW));
        assertEquals("FILE_NOT_CONFIRMED", failure.code());
        verify(uploads, never()).signConfirmed(any(), any());
    }

    @Test
    void openRejectsMissingAndIneligibleVersionsAndFiles() {
        when(materials.find(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));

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

        when(courses.getIfAvailable()).thenReturn(null);
        assertEquals("DEPENDENCY_UNAVAILABLE", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
        when(courses.getIfAvailable()).thenReturn(ports);
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(), List.of(),
                List.of(), List.of()));
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.open(ACTOR, AccessLevel.STUDENT, MATERIAL,
                null, null, "DIRECT_LINK", null, null, null, NOW)));
    }

    @Test
    void referenceOpenRejectsUnavailableIncompatibleAndReplacedFiles() {
        when(courses.getIfAvailable()).thenReturn(null);
        assertEquals("DEPENDENCY_UNAVAILABLE", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, NOW)));
        when(courses.getIfAvailable()).thenReturn(ports);

        CoursePorts.SectionReference pdf = new CoursePorts.SectionReference(new CoursePorts.Binding(UUID.randomUUID(),
                new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL), FILE, CoursePorts.DisplayMode.PDF);
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(pdf);
        when(materials.find(MATERIAL, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_NOT_FOUND", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT, COURSE,
                CONTENT, SECTION, REFERENCE, null, NOW)));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material()));

        MaterialFileEntity otherVersion = new MaterialFileEntity(FILE, UUID.randomUUID(), UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        otherVersion.confirm(OBJECT, 12, "checksum");
        when(files.require(FILE, false)).thenReturn(otherVersion);
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failureCode(() -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, NOW)));

        MaterialFileEntity issued = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "a.pdf",
                "application/pdf", 12, NOW);
        when(files.require(FILE, false)).thenReturn(issued);
        assertEquals("MATERIAL_NOT_PUBLIC", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, NOW)));
        when(files.require(FILE, false)).thenReturn(file());
        CoursePorts.SectionReference image = new CoursePorts.SectionReference(pdf.binding(), FILE,
                CoursePorts.DisplayMode.IMAGE);
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(image);
        assertEquals("MATERIAL_NOT_OPENABLE", failureCode(() -> access.openReference(ACTOR, AccessLevel.STUDENT,
                COURSE, CONTENT, SECTION, REFERENCE, null, NOW)));
        CoursePorts.SectionReference download = new CoursePorts.SectionReference(pdf.binding(), FILE,
                CoursePorts.DisplayMode.DOWNLOAD);
        when(ports.resolveReference(any(), any(), eq(REFERENCE))).thenReturn(download);
        assertEquals("https://bucket.example/signed", access.openReference(ACTOR, AccessLevel.STUDENT, COURSE,
                CONTENT, SECTION, REFERENCE, null, NOW));
    }

    @Test
    void draftPreviewChecksTheMaintainerAndTheOwningVersion() {
        CoursePorts.SectionReference reference = new CoursePorts.SectionReference(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                FILE, CoursePorts.DisplayMode.PDF);
        when(ports.resolveDraftReference(any(), any(), eq(SECTION), eq(REFERENCE))).thenReturn(reference);
        when(files.require(FILE, false)).thenReturn(file());
        when(versions.find(VERSION, false)).thenReturn(Optional.empty());
        assertEquals("MATERIAL_FILE_NOT_FOUND", failureCode(() -> access.previewDraftReference(ACTOR, false, COURSE,
                CONTENT, 3, SECTION, REFERENCE, NOW)));
        when(versions.find(VERSION, false)).thenReturn(Optional.of(version(MaterialVersionStatus.EDITING)));
        assertEquals("https://bucket.example/signed", access.previewDraftReference(ACTOR, false, COURSE, CONTENT,
                3, SECTION, REFERENCE, NOW));
        assertEquals("https://bucket.example/signed", access.previewDraftReference(ACTOR, true, COURSE, CONTENT,
                3, SECTION, REFERENCE, NOW));
        UUID other = UUID.randomUUID();
        assertEquals("MATERIAL_NOT_MAINTAINED", failureCode(() -> access.previewDraftReference(other, false, COURSE,
                CONTENT, 3, SECTION, REFERENCE, NOW)));
    }

    private static String failureCode(org.junit.jupiter.api.function.Executable executable) {
        return assertThrows(io.github.iy88.project2.material.kernel.MaterialFailure.class, executable).code();
    }

    private static MaterialVersionEntity version(io.github.iy88.project2.material.kernel.MaterialVersionStatus status) {
        MaterialVersionEntity version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        version.submit("fp", NOW);
        if (status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.AVAILABLE
                || status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.SUPERSEDED
                || status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.OFF_SHELF) {
            version.approve();
            version.activate(NOW);
        }
        if (status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.SUPERSEDED) {
            version.supersede();
        }
        if (status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.OFF_SHELF) {
            version.offShelf(NOW);
        }
        if (status == io.github.iy88.project2.material.kernel.MaterialVersionStatus.EDITING) {
            return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        }
        return version;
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
        version.approve();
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
}
