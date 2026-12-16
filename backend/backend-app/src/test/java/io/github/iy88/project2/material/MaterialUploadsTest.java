package io.github.iy88.project2.material;

import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.upload.MaterialFileRequest;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploadTicketEntity;
import io.github.iy88.project2.material.upload.MaterialUploadTicketRepository;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Upload ticket and confirmation rules owned by the material slice. */
class MaterialUploadsTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID TICKET = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialUploadTicketRepository tickets = mock(MaterialUploadTicketRepository.class);
    private final MaterialFileRepository files = mock(MaterialFileRepository.class);
    private final MaterialVersionRepository versions = mock(MaterialVersionRepository.class);
    private final MaterialRepository materials = mock(MaterialRepository.class);
    private final MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
    private final MaterialExtractions extractions = mock(MaterialExtractions.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private MaterialUploads uploads;

    @BeforeEach
    void setup() {
        uploads = new MaterialUploads(objects, tickets, files, versions, materials, storage, extractions, tasks, 1000,
                900, 300, 255);
        when(materials.require(MATERIAL, false)).thenReturn(new MaterialEntity(MATERIAL, "Notes", ACTOR, NOW));
        when(storage.allocateKey(any())).thenReturn("project2/dev/material/original/object");
        when(storage.signPut(any(), any(), eq(12L), any())).thenReturn(
                new MaterialObjectStorage.SignedUpload("https://bucket.example/put",
                        Map.of("Content-Type", "application/pdf")));
    }

    @Test
    void issuingRejectsUnsupportedTypesAndOversizedFiles() {
        MaterialVersionEntity version = version();
        assertThrows(MaterialFailure.class, () -> uploads.issueForVersion(version,
                new MaterialFileRequest("a.zip", "application/zip", 12, null, null), UUID.randomUUID(), ACTOR, NOW));
        MaterialFailure tooLarge = assertThrows(MaterialFailure.class, () -> uploads.issueForVersion(version,
                new MaterialFileRequest("a.pdf", "application/pdf", 1001, null, null), UUID.randomUUID(), ACTOR, NOW));
        assertEquals("INVALID_REQUEST", tooLarge.code());
        verify(objects, never()).persist(any());
    }

    @Test
    void uploadAcceptsExactlyOneHundredMiBAndRejectsOneByteMore() {
        long bytes = 100L * 1024 * 1024;
        var configured = new MaterialUploads(objects, tickets, files, versions, materials, storage,
                extractions, tasks, bytes, 900, 300, 8);
        when(storage.signPut(any(), any(), eq(bytes), any())).thenReturn(
                new MaterialObjectStorage.SignedUpload("https://bucket.example/put", Map.of()));
        configured.issueForVersion(version(), new MaterialFileRequest("file.pdf", "application/pdf",
                bytes, null, null), UUID.randomUUID(), ACTOR, NOW);
        verify(storage).signPut(any(), eq("application/pdf"), eq(bytes), any());
        assertThrows(MaterialFailure.class, () -> configured.issueForVersion(version(),
                new MaterialFileRequest("file.pdf", "application/pdf", bytes + 1, null, null),
                UUID.randomUUID(), ACTOR, NOW));
        assertThrows(MaterialFailure.class, () -> configured.issueForVersion(version(),
                new MaterialFileRequest("files.pdf", "application/pdf", bytes, null, null),
                UUID.randomUUID(), ACTOR, NOW));
    }

    @Test
    void issuingCreatesOneObjectTicketAndFile() {
        MaterialVersionEntity version = version();

        var issued = uploads.issueForVersion(version,
                new MaterialFileRequest("notes.pdf", "application/pdf", 12, "SHA-256", "abc"), UUID.randomUUID(),
                ACTOR, NOW);

        assertEquals("https://bucket.example/put", issued.ticket().putUrl());
        assertEquals("notes.pdf", issued.ticket().fileName());
        assertEquals(NOW.plusSeconds(900), issued.ticket().expiresAt());
        verify(objects).persist(any(MaterialObjectEntity.class));
        verify(tickets).persist(any(MaterialUploadTicketEntity.class));
        verify(files).persist(any(MaterialFileEntity.class));
    }

    @Test
    void confirmationRejectsSizeAndChecksumMismatches() {
        var context = new MaterialUploads.ConfirmContext(TICKET, FILE, OBJECT, "key", "application/pdf", 12,
                "SHA-256", "expected");
        stubConfirm(context);
        MaterialFailure size = assertThrows(MaterialFailure.class, () -> uploads.confirm(ACTOR, false, context,
                new MaterialObjectStorage.ObjectStat(11, "application/pdf", "expected"), NOW));
        assertEquals("UPLOAD_MISMATCH", size.code());
        MaterialFailure checksum = assertThrows(MaterialFailure.class, () -> uploads.confirm(ACTOR, false, context,
                new MaterialObjectStorage.ObjectStat(12, "application/pdf", "other"), NOW));
        assertEquals("UPLOAD_MISMATCH", checksum.code());
        MaterialFailure type = assertThrows(MaterialFailure.class, () -> uploads.confirm(ACTOR, false, context,
                new MaterialObjectStorage.ObjectStat(12, "application/zip", "expected"), NOW));
        assertEquals("UPLOAD_MISMATCH", type.code());
        verify(extractions, never()).schedule(any(), any(), any(), any());
    }

    @Test
    void confirmationFreezesTheFileAndSchedulesExtraction() {
        var context = new MaterialUploads.ConfirmContext(TICKET, FILE, OBJECT, "key", "application/pdf", 12,
                "SHA-256", "abc");
        stubConfirm(context);
        var object = new MaterialObjectEntity(OBJECT, "key", "application/pdf", NOW);
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));

        var confirmed = uploads.confirm(ACTOR, false, context,
                new MaterialObjectStorage.ObjectStat(12, "application/pdf", "abc"), NOW);

        assertEquals("CONFIRMED", confirmed.upload().uploadState());
        assertEquals("WAITING", confirmed.upload().extractionState());
        verify(extractions).schedule(any(), any(), any(), eq(NOW));
    }

    @Test
    void aNonMaintainerWhoDidNotIssueTheTicketCannotReuseTheUpload() {
        UUID other = UUID.randomUUID();
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, TICKET, "notes.pdf", "application/pdf", 12,
                NOW);
        when(files.require(FILE, true)).thenReturn(file);
        when(versions.require(VERSION, true)).thenReturn(version());
        when(tickets.find(TICKET, true)).thenReturn(Optional.of(new MaterialUploadTicketEntity(TICKET, OBJECT, ACTOR,
                VERSION, UUID.randomUUID(), "notes.pdf", 12, "application/pdf", "SHA-256", "abc",
                NOW.plusSeconds(900), NOW)));

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> uploads.beginConfirm(other, false, FILE,
                TICKET, NOW));
        assertEquals("UPLOAD_NOT_FOUND", failure.code());
    }

    @Test
    void expiredTicketsCannotBeConfirmed() {
        var context = new MaterialUploads.ConfirmContext(TICKET, FILE, OBJECT, "key", "application/pdf", 12,
                "SHA-256", null);
        stubConfirm(context, NOW.minusSeconds(10));

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> uploads.confirm(ACTOR, false, context,
                new MaterialObjectStorage.ObjectStat(12, "application/pdf", "abc"), NOW));
        assertEquals("UPLOAD_MISMATCH", failure.code());
    }

    @Test
    void replacingTheFileSchedulesCleanupAndDiscardsTheOldExtractionBlocks() {
        MaterialVersionEntity version = version();
        MaterialFileEntity old = new MaterialFileEntity(FILE, VERSION, TICKET, "notes.pdf", "application/pdf", 12,
                NOW);
        old.confirm(OBJECT, 12, "abc");
        var object = new MaterialObjectEntity(OBJECT, "project2/dev/material/original/old", "application/pdf", NOW);
        object.confirm(12, "abc", "SHA-256", "application/pdf");
        when(files.active(VERSION, true)).thenReturn(Optional.of(old));
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));

        var issued = uploads.replace(version,
                new MaterialFileRequest("notes-v2.pdf", "application/pdf", 12, "SHA-256", "def"), FILE, ACTOR,
                NOW);

        assertEquals("notes-v2.pdf", issued.ticket().fileName());
        assertEquals(MaterialUploadState.REPLACED, old.uploadState());
        assertEquals("CLEANUP_PENDING", object.objectStatus());
        verify(files).flush();
        verify(tasks).cleanup(OBJECT, "project2/dev/material/original/old", NOW);
        verify(extractions).discardForReplacement(VERSION);
    }

    @Test
    void previewRejectsAFileFromAnotherVersion() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, TICKET, "notes.pdf", "application/pdf", 12,
                NOW);
        when(files.require(FILE, false)).thenReturn(file);

        MaterialFailure failure = assertThrows(MaterialFailure.class,
                () -> uploads.previewUrl(UUID.randomUUID(), FILE, NOW));
        assertEquals("MATERIAL_FILE_NOT_FOUND", failure.code());
    }

    @Test
    void reissueExtendsTheSameTicketAndObjectKey() {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, TICKET, "notes.pdf", "application/pdf", 12,
                NOW);
        var ticket = new MaterialUploadTicketEntity(TICKET, OBJECT, ACTOR, VERSION, UUID.randomUUID(), "notes.pdf",
                12, "application/pdf", "SHA-256", "abc", NOW.plusSeconds(10), NOW);
        when(files.require(FILE, true)).thenReturn(file);
        when(tickets.find(TICKET, true)).thenReturn(Optional.of(ticket));
        when(objects.find(OBJECT, false)).thenReturn(Optional.of(
                new MaterialObjectEntity(OBJECT, "key", "application/pdf", NOW)));

        uploads.reissue(FILE, ACTOR, NOW);

        assertEquals(NOW.plusSeconds(900), ticket.expiresAt());
        verify(storage).signPut(eq("key"), eq("application/pdf"), eq(12L), eq(NOW.plusSeconds(900)));
    }

    private void stubConfirm(MaterialUploads.ConfirmContext context) {
        stubConfirm(context, NOW.plusSeconds(900));
    }

    private void stubConfirm(MaterialUploads.ConfirmContext context, Instant expiry) {
        MaterialFileEntity file = new MaterialFileEntity(FILE, VERSION, TICKET, "notes.pdf", "application/pdf", 12,
                NOW);
        when(files.require(FILE, true)).thenReturn(file);
        MaterialVersionEntity version = version();
        when(versions.require(VERSION, true)).thenReturn(version);
        when(tickets.find(TICKET, true)).thenReturn(Optional.of(new MaterialUploadTicketEntity(TICKET, OBJECT, ACTOR,
                VERSION, UUID.randomUUID(), "notes.pdf", 12, "application/pdf", "SHA-256", "abc", expiry, NOW)));
    }

    private static MaterialVersionEntity version() {
        return new MaterialVersionEntity(VERSION, MATERIAL, 1, "v1", ACTOR, NOW);
    }
}
