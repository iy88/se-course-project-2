package io.github.iy88.project2.material;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.access.MaterialAccess;
import io.github.iy88.project2.material.access.MaterialOpenFactEntity;
import io.github.iy88.project2.material.access.MaterialOpenFactRepository;
import io.github.iy88.project2.material.access.MaterialOpenFeedHeadEntity;
import io.github.iy88.project2.material.access.MaterialOpenFeedHeadRepository;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.review.MaterialReviews;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.upload.MaterialFileRequest;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

/** Domain rules for material authoring, review decisions and public opening. */
class MaterialLifecycleTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialReviewRepository reviews = mock(MaterialReviewRepository.class);
    private final MaterialFeedbackRevisionRepository feedbackRevisions =
            mock(MaterialFeedbackRevisionRepository.class);
    private final MaterialTakedownRepository takedowns = mock(MaterialTakedownRepository.class);
    private final io.github.iy88.project2.material.version.MaterialCreateRequestRepository createRequests =
            mock(io.github.iy88.project2.material.version.MaterialCreateRequestRepository.class);
    private final MaterialUploads uploads = mock(MaterialUploads.class);
    private final MaterialExtractions extractions = mock(MaterialExtractions.class);
    private final MaterialAccounts accounts = mock(MaterialAccounts.class);
    private final MaterialChangeLogRepository changes = mock(MaterialChangeLogRepository.class);
    private final MaterialExtractionRepository extractionRepository = mock(MaterialExtractionRepository.class);
    private final MaterialOpenFactRepository facts = mock(MaterialOpenFactRepository.class);
    private final MaterialOpenFeedHeadRepository feedHead = mock(MaterialOpenFeedHeadRepository.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<FeedbackPorts.FeedbackScope> feedbackScopes = mock(ObjectProvider.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<io.github.iy88.project2.contracts.course.PublicationPort> publications =
            mock(ObjectProvider.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<io.github.iy88.project2.contracts.course.CoursePorts> courses =
            mock(ObjectProvider.class);

    private MaterialVersions service;

    @BeforeEach
    void setup() {
        service = new MaterialVersions(materials, versions, files, reviews, feedbackRevisions, takedowns,
                createRequests, uploads, extractions, accounts, feedbackScopes, 200, 500);
    }

    @Test
    void submittingWithoutAConfirmedFileIsRejected() {
        MaterialEntity material = material(MaterialVersionStatus.EDITING);
        MaterialVersionEntity version = version(MaterialVersionStatus.EDITING);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, false)).thenReturn(material);
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.empty());
        when(files.active(VERSION, true)).thenReturn(Optional.empty());

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("NO_FILE", failure.code());
        verify(extractions, never()).schedule(any(), any(), any(), any());
    }

    @Test
    void submittingAFrozenFingerprintSchedulesExtractionOnce() {
        MaterialEntity material = material(MaterialVersionStatus.EDITING);
        MaterialVersionEntity version = version(MaterialVersionStatus.EDITING);
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, false)).thenReturn(material);
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.empty());
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(extractions.latest(VERSION)).thenReturn(null);

        var view = service.submit(ACTOR, false, VERSION, null, NOW);

        assertEquals(MaterialVersionStatus.PENDING_REVIEW, view.status());
        assertEquals(MaterialExtractions.fingerprint(file), view.fileSetFingerprint());
        verify(extractions).schedule(eq(version), eq(file), any(), eq(NOW));
    }

    @Test
    void aSecondSubmitWhileAnotherCandidateExistsIsAConflict() {
        MaterialEntity material = material(MaterialVersionStatus.EDITING);
        MaterialVersionEntity version = version(MaterialVersionStatus.EDITING);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, false)).thenReturn(material);
        when(versions.candidate(MATERIAL, false)).thenReturn(Optional.of(version(MaterialVersionStatus.PENDING_REVIEW)));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.submit(ACTOR, false, VERSION, null, NOW));
        assertEquals("CANDIDATE_ALREADY_SUBMITTED", failure.code());
    }

    @Test
    void withdrawRequiresAnUndecidedCandidate() {
        MaterialEntity material = material(MaterialVersionStatus.AVAILABLE);
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, false)).thenReturn(material);

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> service.withdraw(ACTOR, false, VERSION, "reason", NOW));
        assertEquals("REVIEW_ALREADY_DECIDED", failure.code());
    }

    @Test
    void onlyTheMaintainerOrAnAdministratorMayManage() {
        MaterialEntity material = material(MaterialVersionStatus.EDITING);
        when(materials.require(MATERIAL, false)).thenReturn(material);

        assertEquals("MATERIAL_NOT_MAINTAINED", assertThrows(MaterialFailure.class,
                () -> service.management(UUID.randomUUID(), false, MATERIAL)).code());
        when(accounts.summary(ACTOR)).thenReturn(null);
        service.management(ADMIN, true, MATERIAL);
    }

    @Test
    void approvalRequiresReadyExtractionForTheSubmittedFingerprint() {
        MaterialReviews reviewsService = new MaterialReviews(materials, versions, files, reviews,
                extractionRepository, service, changes, publications,
                mock(io.github.iy88.project2.material.upload.MaterialObjectRepository.class),
                mock(io.github.iy88.project2.material.tasks.MaterialTasks.class));
        MaterialVersionEntity version = version(MaterialVersionStatus.PENDING_REVIEW);
        version.submit("fingerprint", NOW);
        when(versions.materialIdOf(VERSION)).thenReturn(MATERIAL);
        when(versions.require(VERSION, true)).thenReturn(version);
        when(materials.require(MATERIAL, true)).thenReturn(material(MaterialVersionStatus.PENDING_REVIEW));
        when(reviews.byVersion(VERSION)).thenReturn(Optional.empty());
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        MaterialExtractionEntity extraction = new MaterialExtractionEntity(UUID.randomUUID(), VERSION, MATERIAL,
                "other-fingerprint", 0, NOW);
        extraction.ready(1, 1, "hash", NOW);
        when(extractionRepository.latest(VERSION)).thenReturn(Optional.of(extraction));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> reviewsService.decide(ADMIN, "ADMIN", VERSION, "APPROVE", null, null, NOW));
        assertEquals("EXTRACTION_NOT_READY", failure.code());
        assertEquals(MaterialExtractionState.READY, extraction.status());
    }

    @Test
    void takedownRequiresAnAvailableVersion() {
        MaterialTakedowns takedownService = new MaterialTakedowns(materials, versions, takedowns, changes, accounts,
                mock(MaterialFileRepository.class),
                mock(io.github.iy88.project2.material.upload.MaterialObjectRepository.class),
                mock(io.github.iy88.project2.material.tasks.MaterialTasks.class), courses, publications);
        when(materials.require(MATERIAL, true)).thenReturn(material(MaterialVersionStatus.OFF_SHELF));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.empty());

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> takedownService.request(ACTOR, false, MATERIAL, "reason", NOW));
        assertEquals("MATERIAL_NOT_AVAILABLE", failure.code());
    }

    private MaterialAccess access() {
        PlatformTransactionManager manager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return mock(TransactionStatus.class);
            }

            @Override
            public void commit(TransactionStatus status) { }

            @Override
            public void rollback(TransactionStatus status) { }
        };
        return new MaterialAccess(materials, versions, files, facts, feedHead, uploads, courses, manager, event -> { });
    }

    @Test
    void openingAPublicMaterialSignsTheConfirmedOriginal() {
        MaterialAccess access = access();
        MaterialEntity material = material(MaterialVersionStatus.AVAILABLE);
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        io.github.iy88.project2.contracts.course.CoursePorts ports =
                mock(io.github.iy88.project2.contracts.course.CoursePorts.class);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(ports.activeProjection(any(), any())).thenReturn(
                new io.github.iy88.project2.contracts.course.CoursePorts.ActiveProjection(
                        java.util.List.of(), java.util.List.of(new io.github.iy88.project2.contracts.course
                                .CoursePorts.Binding(UUID.randomUUID(),
                                new io.github.iy88.project2.contracts.course.CoursePorts.SectionContext(
                                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()), MATERIAL)),
                        java.util.List.of(), java.util.List.of()));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(materials.find(MATERIAL, true)).thenReturn(Optional.of(material));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(version));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(uploads.objectKey(eq(OBJECT))).thenReturn("object-key");
        when(uploads.signObject(eq("object-key"), eq(NOW))).thenReturn("https://bucket.example/signed");
        when(facts.byActorAndVisit(eq(ACTOR), any(), eq(true))).thenReturn(Optional.empty());
        MaterialOpenFeedHeadEntity head = mock(MaterialOpenFeedHeadEntity.class);
        when(head.nextSeq()).thenReturn(1L);
        when(feedHead.lock()).thenReturn(head);

        String url = access.open(ACTOR, io.github.iy88.project2.core.security.access.AccessLevel.STUDENT,
                MATERIAL, null, null, "DIRECT_LINK", null, null, null, NOW);

        assertEquals("https://bucket.example/signed", url);
        verify(facts).persist(any());
    }

    @Test
    void supersededVersionsAreNotOpenable() {
        MaterialAccess access = access();
        MaterialEntity material = material(MaterialVersionStatus.AVAILABLE);
        MaterialVersionEntity version = version(MaterialVersionStatus.SUPERSEDED);
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> access.open(ACTOR, io.github.iy88.project2.core.security.access.AccessLevel.STUDENT,
                        MATERIAL, null, null, "DIRECT_LINK", null, null, null, NOW));
        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
    }

    @Test
    void replayingTheSameCreateKeyReissuesTheUploadOfTheSameMaterial() {
        UUID requestId = UUID.randomUUID();
        String digest = digestOf("Notes", "v1", "notes.pdf", "application/pdf", 12, null, null);
        when(createRequests.find(ACTOR, requestId)).thenReturn(Optional.of(
                new io.github.iy88.project2.material.version.MaterialCreateRequestEntity(ACTOR, requestId, digest,
                        MATERIAL, VERSION, NOW)));
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        var ticket = new io.github.iy88.project2.material.kernel.MaterialViews.UploadTicket(FILE, "notes.pdf",
                UUID.randomUUID(), "https://bucket.example/put", java.util.Map.of(), NOW.plusSeconds(900));
        when(uploads.reissue(eq(FILE), eq(ACTOR), eq(NOW))).thenReturn(
                new MaterialUploads.Issued(ticket, ticket.uploadId(), FILE));

        var created = service.create(ACTOR, false, "Notes", "v1",
                new MaterialFileRequest("notes.pdf", "application/pdf", 12, null, null), requestId, NOW);

        assertEquals(MATERIAL, created.materialId());
        assertEquals(VERSION, created.versionId());
        assertEquals(ticket, created.upload());
        verify(materials, never()).persist(any());
    }

    @Test
    void reusingACreateKeyForADifferentPayloadIsAConflict() {
        UUID requestId = UUID.randomUUID();
        when(createRequests.find(ACTOR, requestId)).thenReturn(Optional.of(
                new io.github.iy88.project2.material.version.MaterialCreateRequestEntity(ACTOR, requestId,
                        "another-digest", MATERIAL, VERSION, NOW)));

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> service.create(ACTOR, false, "Notes",
                "v1", new MaterialFileRequest("notes.pdf", "application/pdf", 12, null, null), requestId, NOW));
        assertEquals("IDEMPOTENCY_CONFLICT", failure.code());
    }

    @Test
    void replayingTheSameVisitTargetDoesNotRecordASecondFact() {
        MaterialAccess access = access();
        MaterialEntity material = material(MaterialVersionStatus.AVAILABLE);
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        io.github.iy88.project2.contracts.course.CoursePorts ports =
                mock(io.github.iy88.project2.contracts.course.CoursePorts.class);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(ports.activeProjection(any(), any())).thenReturn(
                new io.github.iy88.project2.contracts.course.CoursePorts.ActiveProjection(
                        java.util.List.of(), java.util.List.of(new io.github.iy88.project2.contracts.course
                                .CoursePorts.Binding(UUID.randomUUID(),
                                new io.github.iy88.project2.contracts.course.CoursePorts.SectionContext(
                                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()), MATERIAL)),
                        java.util.List.of(), java.util.List.of()));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(materials.find(MATERIAL, true)).thenReturn(Optional.of(material));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(version));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(uploads.objectKey(eq(OBJECT))).thenReturn("object-key");
        when(uploads.signObject(eq("object-key"), eq(NOW))).thenReturn("https://bucket.example/signed");
        UUID visitId = UUID.randomUUID();
        String digest = MaterialExtractions.sha256(
                MATERIAL + ":" + VERSION + ":" + FILE + ":DIRECT_LINK:null:null:null");
        when(facts.byActorAndVisit(ACTOR, visitId, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visitId, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "DIRECT_LINK",
                null, null, null, 1, digest)));

        String url = access.open(ACTOR, io.github.iy88.project2.core.security.access.AccessLevel.STUDENT,
                MATERIAL, null, null, "DIRECT_LINK", null, null, visitId, NOW);

        assertEquals("https://bucket.example/signed", url);
        verify(facts, never()).persist(any());
    }

    @Test
    void aVisitThatAlreadyOpenedAnotherTargetIsRejected() {
        MaterialAccess access = access();
        MaterialEntity material = material(MaterialVersionStatus.AVAILABLE);
        MaterialVersionEntity version = version(MaterialVersionStatus.AVAILABLE);
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, UUID.randomUUID(), "notes.pdf",
                "application/pdf", 12, NOW);
        file.confirm(OBJECT, 12, "checksum");
        io.github.iy88.project2.contracts.course.CoursePorts ports =
                mock(io.github.iy88.project2.contracts.course.CoursePorts.class);
        when(courses.getIfAvailable()).thenReturn(ports);
        when(ports.activeProjection(any(), any())).thenReturn(
                new io.github.iy88.project2.contracts.course.CoursePorts.ActiveProjection(
                        java.util.List.of(), java.util.List.of(new io.github.iy88.project2.contracts.course
                                .CoursePorts.Binding(UUID.randomUUID(),
                                new io.github.iy88.project2.contracts.course.CoursePorts.SectionContext(
                                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()), MATERIAL)),
                        java.util.List.of(), java.util.List.of()));
        when(materials.find(MATERIAL, false)).thenReturn(Optional.of(material));
        when(materials.find(MATERIAL, true)).thenReturn(Optional.of(material));
        when(versions.available(MATERIAL, false)).thenReturn(Optional.of(version));
        when(versions.available(MATERIAL, true)).thenReturn(Optional.of(version));
        when(files.active(VERSION, false)).thenReturn(Optional.of(file));
        when(files.active(VERSION, true)).thenReturn(Optional.of(file));
        when(uploads.objectKey(eq(OBJECT))).thenReturn("object-key");
        when(uploads.signObject(eq("object-key"), eq(NOW))).thenReturn("https://bucket.example/signed");
        UUID visitId = UUID.randomUUID();
        when(facts.byActorAndVisit(ACTOR, visitId, true)).thenReturn(Optional.of(new MaterialOpenFactEntity(
                UUID.randomUUID(), visitId, ACTOR, "STUDENT", true, NOW, MATERIAL, VERSION, FILE, "DIRECT_LINK",
                null, null, null, 1, MaterialExtractions.sha256("another-target"))));

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> access.open(ACTOR, io.github.iy88.project2.core.security.access.AccessLevel.STUDENT,
                        MATERIAL, null, null, "DIRECT_LINK", null, null, visitId, NOW));
        assertEquals("VISIT_TARGET_CONFLICT", failure.code());
    }

    private static String digestOf(String name, String note, String fileName, String mediaType, long size,
            String algorithm, String checksum) {
        return MaterialExtractions.sha256(name + "|" + note + "|" + fileName + "|" + mediaType + "|" + size + "|"
                + algorithm + "|" + checksum);
    }

    private static MaterialEntity material(MaterialVersionStatus status) {
        var material = new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW);
        return material;
    }

    private static MaterialVersionEntity version(MaterialVersionStatus status) {
        var version = new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
        if (status == MaterialVersionStatus.PENDING_REVIEW) {
            version.submit("fingerprint", NOW);
        } else if (status == MaterialVersionStatus.AVAILABLE) {
            version.submit("fingerprint", NOW);
            version.approve();
            version.activate(NOW);
        } else if (status == MaterialVersionStatus.SUPERSEDED) {
            version.submit("fingerprint", NOW);
            version.approve();
            version.activate(NOW);
            version.supersede();
        } else if (status == MaterialVersionStatus.OFF_SHELF) {
            version.submit("fingerprint", NOW);
            version.approve();
            version.activate(NOW);
            version.offShelf(NOW);
        }
        return version;
    }
}
