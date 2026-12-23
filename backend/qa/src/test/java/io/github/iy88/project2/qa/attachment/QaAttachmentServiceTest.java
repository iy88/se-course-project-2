package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** Temporary attachment issuance, confirmation and opening rules. */
class QaAttachmentServiceTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID UPLOAD = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID ATTACHMENT = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-4000-8000-000000000099");
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");
    private static final byte[] PDF = ("%PDF-1.4\n1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj\n"
            + "2 0 obj<</Type /Pages /Count 1 /Kids [3 0 R]>>endobj\n"
            + "3 0 obj<</Type /Page /Parent 2 0 R>>endobj\n%%EOF\n").getBytes(StandardCharsets.UTF_8);
    private static final String CHECKSUM = sha256Hex(PDF);

    private final QaAttachmentUploadRepository uploads = mock(QaAttachmentUploadRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentRepository attachments = mock(QaAttachmentRepository.class);
    private final QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
    private final QaAttachmentTasks tasks = mock(QaAttachmentTasks.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaAttachmentSessionGuard guard = mock(QaAttachmentSessionGuard.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<QaPorts.QaReadPort> readPorts = mock(ObjectProvider.class);
    private QaAttachmentService service;

    @BeforeEach
    void setup() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        when(readPorts.getIfAvailable()).thenReturn(reads);
        when(reads.readOwnedSnapshot(ACTOR, SESSION, null)).thenReturn(snapshot(null));
        when(storage.allocateKey(any())).thenReturn("project2/dev/qa/attachment/original/object");
        when(storage.signPut(any(), any(), any(Long.class), any())).thenReturn(
                new QaAttachmentStorage.SignedUpload("https://bucket.example/put", Map.of("Content-Type", "application/pdf")));
        when(guard.lockOwnedForAttachmentWriteInTx(ACTOR, SESSION))
                .thenReturn(QaAttachmentSessionGuard.SessionWriteState.WRITABLE);
        service = customService(3600, 1024, QaAttachmentService.DEFAULT_UPLOAD_URL_TTL_SECONDS,
                QaAttachmentService.DEFAULT_READ_URL_TTL_SECONDS);
    }

    @Test
    void issuingRejectsUnsupportedSizeAlgorithmAndChecksumBeforeStorage() {
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION, request("a.zip", "application/zip", 12,
                "SHA-256", CHECKSUM))).isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION, request("a.pdf", "application/pdf", 1025,
                "SHA-256", CHECKSUM))).isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION, request("a.pdf", "application/pdf", 12,
                "MD5", CHECKSUM))).isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION, request("a.pdf", "application/pdf", 12,
                "SHA-256", "not-a-checksum"))).isInstanceOf(QaAttachmentFailure.class);
        verify(storage, never()).signPut(any(), any(), any(Long.class), any());
        verify(uploads, never()).save(any());
    }

    @Test
    void issuingRejectsArchivedSessions() {
        when(guard.lockOwnedForAttachmentWriteInTx(ACTOR, SESSION))
                .thenReturn(QaAttachmentSessionGuard.SessionWriteState.ARCHIVED);

        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION,
                request("notes.pdf", "application/pdf", PDF.length, "SHA256", CHECKSUM)))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        verify(storage, never()).allocateKey(any());
    }

    @Test
    void issuingCreatesObjectTicketAndReturnsSignedTicket() {
        var ticket = service.beginUpload(ACTOR, SESSION,
                request("notes.pdf", "application/pdf", PDF.length, "SHA256", CHECKSUM));

        assertThat(ticket.uploadId()).isNotNull();
        assertThat(ticket.putUrl()).isEqualTo("https://bucket.example/put");
        assertThat(ticket.uploadExpiresAt()).isEqualTo(NOW.plusSeconds(900));
        verify(objects).save(any(QaAttachmentObjectEntity.class));
        verify(uploads).save(any(QaAttachmentUploadEntity.class));
        verify(tasks).cleanupUpload(ticket.uploadId(), NOW.plusSeconds(900)
                .plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        verify(storage).signPut(eq("project2/dev/qa/attachment/original/object"), eq("application/pdf"),
                eq((long) PDF.length), eq(NOW.plusSeconds(900)));
    }

    @Test
    void replayWithSameRequestRenewsSignatureButDifferentSpecificationConflicts() {
        QaAttachmentUploadEntity existing = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, REQUEST, OBJECT, PDF.length, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", PDF.length), NOW.minusSeconds(10), NOW);
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        when(uploads.findLockedByRequest(ACTOR, SESSION, REQUEST))
                .thenReturn(Optional.of(existing));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        var ticket = service.beginUpload(ACTOR, SESSION, new QaAttachmentService.BeginUpload(REQUEST, "notes.pdf", new QaAttachmentService.FileSpec("application/pdf", PDF.length, "SHA-256", CHECKSUM)));

        assertThat(ticket.uploadId()).isEqualTo(UPLOAD);
        assertThat(ticket.uploadExpiresAt()).isEqualTo(NOW.plusSeconds(900));
        assertThat(existing.latestSignatureExpiry()).isEqualTo(NOW.plusSeconds(900));
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION,
                new QaAttachmentService.BeginUpload(REQUEST, "other.pdf", new QaAttachmentService.FileSpec("application/pdf", PDF.length, "SHA-256", CHECKSUM))))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
    }

    @Test
    void reissueCapsSignatureAtTheUploadWindowEnd() {
        QaAttachmentUploadEntity existing = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, REQUEST, OBJECT, PDF.length, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", PDF.length), NOW.minusSeconds(3500), NOW.minusSeconds(3500));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(3500));
        when(uploads.findLockedByRequest(ACTOR, SESSION, REQUEST))
                .thenReturn(Optional.of(existing));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        var ticket = service.beginUpload(ACTOR, SESSION, new QaAttachmentService.BeginUpload(REQUEST, "notes.pdf", new QaAttachmentService.FileSpec("application/pdf", PDF.length, "SHA-256", CHECKSUM)));

        assertThat(ticket.uploadExpiresAt()).isEqualTo(NOW.plusSeconds(100));
        assertThat(existing.latestSignatureExpiry()).isEqualTo(NOW.plusSeconds(100));
    }

    @Test
    void reissueRejectsUploadsPastTheUploadWindowWithoutSigning() {
        QaAttachmentUploadEntity existing = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, REQUEST, OBJECT, PDF.length, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", PDF.length), NOW.minusSeconds(3600), NOW.minusSeconds(3600));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(3600));
        when(uploads.findLockedByRequest(ACTOR, SESSION, REQUEST))
                .thenReturn(Optional.of(existing));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION, new QaAttachmentService.BeginUpload(REQUEST, "notes.pdf", new QaAttachmentService.FileSpec("application/pdf", PDF.length, "SHA-256", CHECKSUM))))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
        verify(storage, never()).signPut(any(), any(), anyLong(), any());
    }

    @Test
    void issuingAndConfirmationRevalidateSessionInsideTheTransaction() throws Exception {
        when(guard.lockOwnedForAttachmentWriteInTx(ACTOR, SESSION))
                .thenReturn(QaAttachmentSessionGuard.SessionWriteState.ARCHIVED,
                        QaAttachmentSessionGuard.SessionWriteState.MISSING);
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION,
                request("notes.pdf", "application/pdf", PDF.length, "SHA-256", CHECKSUM)))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        verify(objects, never()).save(any());

        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(fullStat(NOW, PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(storage).inspect("prefix/key", PDF.length);
        verify(uploads, never()).findLocked(UPLOAD, SESSION);
        verify(attachments, never()).save(any());
    }

    @Test
    void confirmationInspectsStorageBeforeLockingSessionAndTicket() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(uploads.findLocked(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(fullStat(NOW, PDF)));
        when(attachments.save(any(QaAttachmentEntity.class))).thenAnswer(call -> call.getArgument(0));

        var view = service.confirmUpload(ACTOR, SESSION, UPLOAD);

        assertThat(view.availability()).isEqualTo("AVAILABLE");
        var order = inOrder(storage, guard, uploads, objects);
        order.verify(storage).inspect("prefix/key", PDF.length);
        order.verify(guard).lockOwnedForAttachmentWriteInTx(ACTOR, SESSION);
        order.verify(uploads).findLocked(UPLOAD, SESSION);
        order.verify(objects).findLocked(OBJECT);
    }

    @Test
    void confirmationRejectsSizeChecksumAndFileTypeMismatches() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));

        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectStat(PDF.length - 1, "application/pdf", CHECKSUM, PDF, NOW, PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));

        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectStat(PDF.length, "application/pdf", "0".repeat(64), PDF, NOW, PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));

        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(fullStat(NOW,
                "not a pdf".getBytes(StandardCharsets.UTF_8))));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));

        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectStat(PDF.length, "image/png", CHECKSUM, PDF, NOW, PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
        verify(attachments, never()).save(any());
    }

    @Test
    void confirmationUsesProviderExpiryIndependentOfUploadWindow() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        Instant writeTime = NOW.minusSeconds(120);
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(uploads.findLocked(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(fullStat(writeTime, PDF, NOW.plusSeconds(90000))));
        when(attachments.save(any(QaAttachmentEntity.class))).thenAnswer(call -> call.getArgument(0));

        var view = service.confirmUpload(ACTOR, SESSION, UPLOAD);

        assertThat(view.expiresAt()).isEqualTo(NOW.plusSeconds(90000));
        assertThat(view.availability()).isEqualTo("AVAILABLE");
        org.mockito.ArgumentCaptor<QaAttachmentEntity> saved =
                org.mockito.ArgumentCaptor.forClass(QaAttachmentEntity.class);
        verify(attachments).save(saved.capture());
        assertThat(saved.getValue().storedAt()).isEqualTo(writeTime);
        verify(tasks).cleanupAttachment(view.attachmentId(), NOW.plusSeconds(90000));
    }

    @Test
    void confirmationRetryProjectsCurrentAvailabilityWithoutReadingStorage() throws Exception {
        QaAttachmentUploadEntity ticket = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, REQUEST, OBJECT, PDF.length, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", PDF.length), NOW.minusSeconds(1000), NOW.minusSeconds(4000));
        ticket.confirm(ATTACHMENT);
        QaAttachmentEntity expired = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW.minusSeconds(4000), NOW.minusSeconds(1));
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(uploads.findLocked(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(expired));

        var view = service.confirmUpload(ACTOR, SESSION, UPLOAD);

        assertThat(view.attachmentId()).isEqualTo(ATTACHMENT);
        assertThat(view.availability()).isEqualTo("EXPIRED");
        verify(storage, never()).inspect(any(), anyLong());
    }

    @Test
    void confirmationRejectsExpiredTicketsAndAlreadyExpiredObjects() throws Exception {
        QaAttachmentUploadEntity expiredTicket = issuedTicket(NOW.minusSeconds(1));
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(expiredTicket));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.getMessage()).contains("expired"));
        verify(storage, never()).inspect(any(), anyLong());

        QaAttachmentUploadEntity liveTicket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(liveTicket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(
                fullStat(NOW.minusSeconds(3600), PDF, NOW)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
        verify(attachments, never()).save(any());
    }

    @Test
    void confirmationDistinguishesMissingFromUnknownStorageAndNeedsWriteTime() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));

        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(409));

        doThrow(new IOException("unavailable")).when(storage).inspect("prefix/key", PDF.length);
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        org.mockito.Mockito.doReturn(Optional.of(
                new QaAttachmentStorage.ObjectStat(PDF.length, "application/pdf", CHECKSUM, PDF, null, PDF)))
                .when(storage).inspect("prefix/key", PDF.length);
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
    }

    @Test
    void confirmationCreatesOneAttachmentAndRetryReturnsSameResult() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket(NOW.plusSeconds(900));
        QaAttachmentObjectEntity object = issuedObject();
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(uploads.findLocked(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.inspect("prefix/key", PDF.length)).thenReturn(Optional.of(fullStat(NOW, PDF)));
        when(attachments.save(any(QaAttachmentEntity.class))).thenAnswer(call -> call.getArgument(0));

        var view = service.confirmUpload(ACTOR, SESSION, UPLOAD);

        assertThat(view.availability()).isEqualTo("AVAILABLE");
        assertThat(view.filename()).isEqualTo("notes.pdf");
        assertThat(view.expiresAt()).isNull();
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
        assertThat(ticket.confirmedAttachmentId()).isEqualTo(view.attachmentId());
        verify(tasks, never()).cleanupAttachment(any(), any());
        verify(storage, never()).probe(any());

        QaAttachmentEntity saved = new QaAttachmentEntity(view.attachmentId(), SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW, null);
        when(attachments.findByIdAndSessionId(view.attachmentId(), SESSION)).thenReturn(Optional.of(saved));
        var retried = service.confirmUpload(ACTOR, SESSION, UPLOAD);
        assertThat(retried.attachmentId()).isEqualTo(view.attachmentId());
        assertThat(retried.availability()).isEqualTo("AVAILABLE");
    }

    @Test
    void openingUsesLightweightProbeAndCapsLinkAtConfiguredTtlAndExpiry() throws Exception {
        QaAttachmentEntity live = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW, NOW.plusSeconds(120));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(PDF.length, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectMeta(PDF.length, "application/pdf", NOW, live.expiresAt())));
        when(storage.signGet(eq("prefix/key"), any())).thenReturn("https://bucket.example/get");

        assertThat(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).isEqualTo("https://bucket.example/get");
        verify(storage).signGet("prefix/key", NOW.plusSeconds(120));
        verify(storage, never()).stat(any());
        verify(storage, never()).inspect(any(), anyLong());

        service = customService(3600, 1024, 900, 60);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectMeta(PDF.length, "application/pdf", NOW, live.expiresAt())));
        assertThat(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).isEqualTo("https://bucket.example/get");
        verify(storage).signGet("prefix/key", NOW.plusSeconds(60));
    }

    @Test
    void missingExpiryHeaderKeepsKnownCutoffForSignedPreview() throws IOException {
        Instant cutoff = NOW.plusSeconds(120);
        var attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", PDF.length, NOW, NOW.plusSeconds(3600));
        var current = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", PDF.length, NOW, cutoff);
        var object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(PDF.length, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(current));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectMeta(PDF.length, "application/pdf", NOW)));
        when(storage.signGet("prefix/key", cutoff)).thenReturn("https://bucket.example/get");

        assertThat(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).isEqualTo("https://bucket.example/get");
        assertThat(current.expiresAt()).isEqualTo(cutoff);
        verify(storage).signGet("prefix/key", cutoff);
        verify(tasks, never()).cleanupAttachment(any(), any());
    }

    @Test
    void signingFailureIsRetryableWhenLifecycleExpiryIsUnknown() throws IOException {
        var live = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", PDF.length, NOW, null);
        var object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(PDF.length, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(
                new QaAttachmentStorage.ObjectMeta(PDF.length, "application/pdf", NOW)));
        when(storage.signGet("prefix/key", NOW.plusSeconds(300)))
                .thenReturn(null, " ")
                .thenThrow(new IllegalStateException("signing temporarily failed"))
                .thenReturn("https://bucket.example/view");
        for (int index = 0; index < 3; index++) {
            assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                    .isInstanceOfSatisfying(QaAttachmentFailure.class, failure -> {
                        assertThat(failure.statusCode()).isEqualTo(503);
                        assertThat(failure.code()).isEqualTo("STORAGE_UNAVAILABLE");
                    });
        }
        assertThat(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).endsWith("/view");
        assertThat(live.objectMissingAt()).isNull();
        verify(tasks, never()).cleanupAttachment(any(), any());
        verify(storage, never()).delete(any());
    }

    @Test
    void openingRejectsExpiredMissingAndForeignAttachments() throws Exception {
        QaAttachmentEntity expired = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW.minusSeconds(4000), NOW.minusSeconds(10));
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ATTACHMENT_EXPIRED"));
        verify(storage, never()).probe(any());

        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
    }

    @Test
    void openingMissingObjectReportsMissingAndSchedulesCleanup() throws Exception {
        QaAttachmentEntity live = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW, NOW.plusSeconds(120));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(PDF.length, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.probe("prefix/key")).thenReturn(Optional.empty());
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ATTACHMENT_MISSING"));
        assertThat(live.objectMissingAt()).isEqualTo(NOW);
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
        verify(tasks).cleanupAttachment(ATTACHMENT, NOW);
    }

    @Test
    void openingTreatsStorageErrorsAsUnavailableAndSizeMismatchAsMissing() throws Exception {
        QaAttachmentEntity live = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", PDF.length, NOW, NOW.plusSeconds(120));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(PDF.length, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        doThrow(new IOException("unknown")).when(storage).probe("prefix/key");
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        org.mockito.Mockito.doReturn(Optional.of(
                new QaAttachmentStorage.ObjectMeta(PDF.length + 1, "application/pdf", NOW)))
                .when(storage).probe("prefix/key");
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(410));
    }

    private QaAttachmentService customService(long ttlSeconds, long maxBytes, long uploadTtl, long readTtl) {
        var lifecycle = new QaAttachmentLifecycle(attachments, storage, tasks, transactionManager, objects);
        return new QaAttachmentService(uploads, objects, attachments, storage, lifecycle, tasks, readPorts,
                transactionManager, Clock.fixed(NOW, ZoneOffset.UTC), ttlSeconds, maxBytes, uploadTtl,
                readTtl, guard, null, QaAttachmentLimits.defaults());
    }

    private QaAttachmentUploadEntity issuedTicket(Instant expiry) {
        return new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, REQUEST, OBJECT, PDF.length, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", PDF.length), expiry, NOW);
    }

    private static QaAttachmentObjectEntity issuedObject() {
        return new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
    }

    private static QaAttachmentStorage.ObjectStat fullStat(Instant writeTime, byte[] content) {
        return fullStat(writeTime, content, null);
    }

    private static QaAttachmentStorage.ObjectStat fullStat(Instant writeTime, byte[] content, Instant expiry) {
        return new QaAttachmentStorage.ObjectStat(content.length, "application/pdf", sha256Hex(content), java.util.Arrays.copyOf(content, Math.min(64, content.length)), writeTime, content, expiry);
    }

    private static QaAttachmentService.BeginUpload request(String filename, String mediaType, long size,
            String algorithm, String checksum) {
        return new QaAttachmentService.BeginUpload(REQUEST, filename, new QaAttachmentService.FileSpec(mediaType, size, algorithm, checksum));
    }

    private static QaViews.SessionSnapshot snapshot(Instant archivedAt) {
        return new QaViews.SessionSnapshot(SESSION, null, "0", "0", null, null, archivedAt, null, List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null, null);
    }

    private static String specHash(String filename, long size) {
        return sha256Hex((REQUEST + "|" + filename + "|application/pdf|" + size + "|" + CHECKSUM)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
