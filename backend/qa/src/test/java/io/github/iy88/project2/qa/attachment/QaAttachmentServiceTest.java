package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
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
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");
    private static final byte[] PDF = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
    private static final String CHECKSUM = sha256Hex(PDF);

    private final QaAttachmentUploadRepository uploads = mock(QaAttachmentUploadRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentRepository attachments = mock(QaAttachmentRepository.class);
    private final QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
    private final QaAttachmentTasks tasks = mock(QaAttachmentTasks.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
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
                new QaAttachmentStorage.SignedUpload("https://bucket.example/put",
                        Map.of("Content-Type", "application/pdf")));
        service = new QaAttachmentService(uploads, objects, attachments, storage, tasks, readPorts,
                transactionManager, Clock.fixed(NOW, ZoneOffset.UTC), 3600, 1024);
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
        when(reads.readOwnedSnapshot(ACTOR, SESSION, null)).thenReturn(snapshot(NOW));

        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION,
                request("notes.pdf", "application/pdf", 12, "SHA256", CHECKSUM)))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SESSION_ARCHIVED"));
        verify(storage, never()).allocateKey(any());
    }

    @Test
    void issuingCreatesObjectTicketAndReturnsSignedTicket() {
        var ticket = service.beginUpload(ACTOR, SESSION,
                request("notes.pdf", "application/pdf", 12, "SHA256", CHECKSUM));

        assertThat(ticket.uploadId()).isNotNull();
        assertThat(ticket.putUrl()).isEqualTo("https://bucket.example/put");
        assertThat(ticket.uploadExpiresAt()).isEqualTo(NOW.plusSeconds(900));
        verify(objects).save(any(QaAttachmentObjectEntity.class));
        verify(uploads).save(any(QaAttachmentUploadEntity.class));
        verify(tasks).cleanupUpload(ticket.uploadId(), NOW.plusSeconds(900)
                .plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        verify(storage).signPut(eq("project2/dev/qa/attachment/original/object"), eq("application/pdf"), eq(12L),
                eq(NOW.plusSeconds(900)));
    }

    @Test
    void replayWithSameRequestRenewsSignatureButDifferentSpecificationConflicts() {
        QaAttachmentUploadEntity existing = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR,
                UUID.fromString("00000000-0000-4000-8000-000000000099"), OBJECT, 12, "notes.pdf",
                "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", 12), NOW.minusSeconds(10), NOW);
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        when(uploads.findByIssuerIdAndSessionIdAndRequestId(ACTOR, SESSION, existing.requestId()))
                .thenReturn(Optional.of(existing));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        var ticket = service.beginUpload(ACTOR, SESSION, new QaAttachmentService.BeginUpload(existing.requestId(),
                "notes.pdf", new QaAttachmentService.FileSpec("application/pdf", 12, "SHA-256", CHECKSUM)));

        assertThat(ticket.uploadId()).isEqualTo(UPLOAD);
        assertThat(existing.latestSignatureExpiry()).isEqualTo(NOW.plusSeconds(900));
        assertThatThrownBy(() -> service.beginUpload(ACTOR, SESSION,
                new QaAttachmentService.BeginUpload(existing.requestId(), "other.pdf",
                        new QaAttachmentService.FileSpec("application/pdf", 12, "SHA-256", CHECKSUM))))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REQUEST_ID_REUSED"));
    }

    @Test
    void confirmationRejectsSizeChecksumAndFileTypeMismatches() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket();
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));

        when(storage.stat("prefix/key")).thenReturn(Optional.of(stat(11, CHECKSUM, PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));

        when(storage.stat("prefix/key")).thenReturn(Optional.of(stat(12, "0".repeat(64), PDF)));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));

        when(storage.stat("prefix/key")).thenReturn(Optional.of(stat(12, CHECKSUM, "not a pdf".getBytes())));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
        verify(attachments, never()).save(any());
    }

    @Test
    void confirmationCreatesOneAttachmentAndRetryReturnsSameResult() throws Exception {
        QaAttachmentUploadEntity ticket = issuedTicket();
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        QaAttachmentStorage.ObjectStat stat = stat(12, CHECKSUM, PDF);
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(uploads.findLocked(UPLOAD, SESSION)).thenReturn(Optional.of(ticket));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.stat("prefix/key")).thenReturn(Optional.of(stat));
        when(attachments.save(any(QaAttachmentEntity.class))).thenAnswer(call -> call.getArgument(0));

        var view = service.confirmUpload(ACTOR, SESSION, UPLOAD);

        assertThat(view.availability()).isEqualTo("AVAILABLE");
        assertThat(view.filename()).isEqualTo("notes.pdf");
        assertThat(view.expiresAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
        assertThat(ticket.confirmedAttachmentId()).isEqualTo(view.attachmentId());
        verify(tasks).cleanupAttachment(view.attachmentId(), NOW.plusSeconds(3600));

        QaAttachmentEntity saved = new QaAttachmentEntity(view.attachmentId(), SESSION, OBJECT, "notes.pdf",
                "application/pdf", 12, NOW, NOW.plusSeconds(3600));
        when(attachments.findByIdAndSessionId(view.attachmentId(), SESSION)).thenReturn(Optional.of(saved));
        var retried = service.confirmUpload(ACTOR, SESSION, UPLOAD);
        assertThat(retried.attachmentId()).isEqualTo(view.attachmentId());
        assertThat(retried.availability()).isEqualTo("AVAILABLE");
    }

    @Test
    void confirmationRejectsExpiredTicketAndUnknownOrForeignUploads() throws Exception {
        QaAttachmentUploadEntity expired = new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR, UUID.randomUUID(),
                OBJECT, 12, "notes.pdf", "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", 12),
                NOW.minusSeconds(10), NOW.minusSeconds(1000));
        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.getMessage()).contains("expired"));

        when(uploads.findByIdAndSessionId(UPLOAD, SESSION)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirmUpload(ACTOR, SESSION, UPLOAD))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        verify(storage, never()).stat(any());
    }

    @Test
    void openingRejectsExpiredMissingAndForeignAttachments() throws Exception {
        QaAttachmentEntity expired = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", 12, NOW.minusSeconds(4000), NOW.minusSeconds(10));
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ATTACHMENT_EXPIRED"));
        verify(storage, never()).stat(any());

        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
    }

    @Test
    void openingSignsAtMostUntilAttachmentExpiryAndMissingObjectBecomesExpired() throws Exception {
        QaAttachmentEntity live = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", 12, NOW, NOW.plusSeconds(120));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW);
        object.confirm(12, CHECKSUM, "application/pdf");
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(storage.stat("prefix/key")).thenReturn(Optional.of(stat(12, CHECKSUM, PDF)));
        when(storage.signGet(eq("prefix/key"), any())).thenReturn("https://bucket.example/get");

        assertThat(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).isEqualTo("https://bucket.example/get");
        verify(storage).signGet("prefix/key", NOW.plusSeconds(120));

        when(storage.stat("prefix/key")).thenReturn(Optional.empty());
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(live));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, ATTACHMENT))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ATTACHMENT_EXPIRED"));
        assertThat(live.objectMissingAt()).isEqualTo(NOW);
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
    }

    private QaAttachmentUploadEntity issuedTicket() {
        return new QaAttachmentUploadEntity(UPLOAD, SESSION, ACTOR,
                UUID.fromString("00000000-0000-4000-8000-000000000099"), OBJECT, 12, "notes.pdf",
                "application/pdf", "SHA-256", CHECKSUM, specHash("notes.pdf", 12), NOW.plusSeconds(900), NOW);
    }

    private static QaAttachmentService.BeginUpload request(String filename, String mediaType, long size,
            String algorithm, String checksum) {
        return new QaAttachmentService.BeginUpload(UUID.fromString("00000000-0000-4000-8000-000000000099"),
                filename, new QaAttachmentService.FileSpec(mediaType, size, algorithm, checksum));
    }

    private static QaViews.SessionSnapshot snapshot(Instant archivedAt) {
        return new QaViews.SessionSnapshot(SESSION, null, "0", "0", null, null, archivedAt, null, List.of(),
                List.of(), QaViews.ContextUsage.unavailable(), List.of(), null);
    }

    private static QaAttachmentStorage.ObjectStat stat(long size, String checksum, byte[] header) {
        return new QaAttachmentStorage.ObjectStat(size, "application/pdf", checksum, header);
    }

    private static String specHash(String filename, long size) {
        return sha256Hex((UUID.fromString("00000000-0000-4000-8000-000000000099") + "|" + filename
                + "|application/pdf|" + size + "|" + CHECKSUM).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
