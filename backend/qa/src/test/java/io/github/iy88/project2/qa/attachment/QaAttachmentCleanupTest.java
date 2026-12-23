package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class QaAttachmentCleanupTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000020");
    private static final UUID UPLOAD = UUID.fromString("00000000-0000-4000-8000-000000000021");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000022");
    private static final UUID ATTACHMENT = UUID.fromString("00000000-0000-4000-8000-000000000023");
    private static final UUID EXTRACTION = UUID.fromString("00000000-0000-4000-8000-000000000024");
    private static final UUID DERIVED = UUID.fromString("00000000-0000-4000-8000-000000000025");
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");

    private final QaAttachmentUploadRepository uploads = mock(QaAttachmentUploadRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentRepository attachments = mock(QaAttachmentRepository.class);
    private final QaAttachmentExtractionRepository extractions = mock(QaAttachmentExtractionRepository.class);
    private final QaAttachmentTextSegmentRepository segments = mock(QaAttachmentTextSegmentRepository.class);
    private final QaAttachmentImageRepository images = mock(QaAttachmentImageRepository.class);
    private final QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private QaAttachmentCleanup cleanup;

    @BeforeEach
    void setup() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        cleanup = new QaAttachmentCleanup(uploads, objects, attachments, extractions, segments, images, storage, transactionManager);
    }

    @Test
    void orphanCleanupProtectsImagesOfAnActivelyRenewedExtraction() throws Exception {
        UUID epoch = UUID.randomUUID();
        var object = new QaAttachmentObjectEntity(DERIVED, "prefix/derived", "image/png", NOW.minusSeconds(1_900));
        object.stageDerived(epoch);
        when(objects.findLocked(DERIVED)).thenReturn(Optional.of(object));
        when(extractions.executionLive(epoch, NOW.minusSeconds(120))).thenReturn(true);

        cleanup.processObjectCleanup(DERIVED, NOW);

        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.STAGED);
        verify(storage, never()).delete("prefix/derived");

        cleanup.processObjectCleanup(DERIVED, NOW.plusSeconds(120));

        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
        verify(storage).delete("prefix/derived");
    }

    @Test
    void expiredUnconfirmedUploadMovesToPendingThenDeleted() throws Exception {
        QaAttachmentUploadEntity upload = new QaAttachmentUploadEntity(UPLOAD, SESSION, UUID.randomUUID(), UUID.randomUUID(), OBJECT, 12, "notes.pdf", "application/pdf", "SHA-256", "a".repeat(64), "spec", NOW.minusSeconds(4000), NOW.minusSeconds(5000));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(5000));
        when(uploads.findUnconfirmedExpired(any(), eq(QaAttachmentObjectState.DELETED), any(Pageable.class)))
                .thenReturn(List.of(upload));
        when(uploads.findLockedById(UPLOAD)).thenReturn(Optional.of(upload));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));

        assertThat(cleanup.cleanupExpiredUploads(NOW, 10)).isEqualTo(1);

        verify(storage).delete("prefix/key");
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
    }

    @Test
    void naturalExpiryKeepsMetadataWithoutClaimingOssDeletion() throws Exception {
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", 12, NOW.minusSeconds(4000), NOW.minusSeconds(10));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(4000));
        object.confirm(12, "a".repeat(64), "application/pdf");
        when(attachments.findExpired(eq(NOW), any(Pageable.class))).thenReturn(List.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(extractions.findByAttachmentId(ATTACHMENT)).thenReturn(List.of());

        assertThat(cleanup.cleanupExpiredAttachments(NOW, 10)).isEqualTo(1);

        verify(storage, org.mockito.Mockito.never()).delete("prefix/key");
        assertThat(attachment.objectMissingAt()).isNull();
        assertThat(attachment.availableAt(NOW)).isFalse();
        assertThat(attachment.filename()).isEqualTo("notes.pdf");
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
    }

    @Test
    void naturalExpiryPurgesExtractionButLeavesObjectsToOss() throws Exception {
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", 12, NOW.minusSeconds(4000), NOW.minusSeconds(10));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/original", "application/pdf", NOW.minusSeconds(4000));
        object.confirm(12, "a".repeat(64), "application/pdf");
        QaAttachmentObjectEntity derived = new QaAttachmentObjectEntity(DERIVED, "prefix/derived", "image/png", NOW.minusSeconds(3900));
        derived.confirm(5, "b".repeat(64), "image/png");
        QaAttachmentExtractionEntity extraction = new QaAttachmentExtractionEntity(EXTRACTION, ATTACHMENT, "a".repeat(64), "1", NOW.minusSeconds(3900));
        QaAttachmentImageEntity image = new QaAttachmentImageEntity(UUID.randomUUID(), EXTRACTION, 0, "PAGE", "p=1", 1, "DERIVED", "image/png", "b".repeat(64), DERIVED);
        when(attachments.findExpired(eq(NOW), any(Pageable.class))).thenReturn(List.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(DERIVED)).thenReturn(Optional.of(derived));
        when(extractions.findByAttachmentId(ATTACHMENT)).thenReturn(List.of(extraction));
        when(images.findByExtractionIdOrderByOrdinalAsc(EXTRACTION)).thenReturn(List.of(image));

        assertThat(cleanup.cleanupExpiredAttachments(NOW, 10)).isEqualTo(1);

        verify(storage, org.mockito.Mockito.never()).delete("prefix/original");
        verify(storage, org.mockito.Mockito.never()).delete("prefix/derived");
        verify(segments).deleteByExtractionId(EXTRACTION);
        verify(images).deleteByExtractionId(EXTRACTION);
        verify(extractions).delete(extraction);
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
        assertThat(derived.objectState()).isEqualTo(QaAttachmentObjectState.CONFIRMED);
        assertThat(attachment.objectMissingAt()).isNull();
        assertThat(attachment.availableAt(NOW)).isFalse();
    }

    @Test
    void confirmedMissingOriginalStillReclaimsDerivedObjectAndKeepsAttachmentMetadata() throws Exception {
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", 12, NOW.minusSeconds(4000), NOW.plusSeconds(3600));
        attachment.markObjectMissing(NOW.minusSeconds(5));
        QaAttachmentObjectEntity deletedOriginal = new QaAttachmentObjectEntity(OBJECT, "prefix/original", "application/pdf", NOW.minusSeconds(4000));
        deletedOriginal.confirm(12, "a".repeat(64), "application/pdf");
        deletedOriginal.deleted();
        QaAttachmentObjectEntity derived = new QaAttachmentObjectEntity(DERIVED, "prefix/derived", "image/png", NOW.minusSeconds(3900));
        derived.confirm(5, "b".repeat(64), "image/png");
        QaAttachmentExtractionEntity extraction = new QaAttachmentExtractionEntity(EXTRACTION, ATTACHMENT, "a".repeat(64), "1", NOW.minusSeconds(3900));
        QaAttachmentImageEntity image = new QaAttachmentImageEntity(UUID.randomUUID(), EXTRACTION, 0, "PAGE", "p=1", 1, "DERIVED", "image/png", "b".repeat(64), DERIVED);
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findById(ATTACHMENT)).thenReturn(Optional.of(attachment));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(deletedOriginal));
        when(objects.findLocked(DERIVED)).thenReturn(Optional.of(derived));
        when(extractions.findByAttachmentId(ATTACHMENT)).thenReturn(List.of(extraction));
        when(images.findByExtractionIdOrderByOrdinalAsc(EXTRACTION)).thenReturn(List.of(image));

        cleanup.processAttachmentCleanup(ATTACHMENT, NOW);

        verify(storage).delete("prefix/derived");
        verify(storage, org.mockito.Mockito.never()).delete("prefix/original");
        verify(segments).deleteByExtractionId(EXTRACTION);
        verify(images).deleteByExtractionId(EXTRACTION);
        verify(extractions).delete(extraction);
        assertThat(derived.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
        assertThat(attachment.filename()).isEqualTo("deck.pdf");
        assertThat(attachment.objectMissingAt()).isEqualTo(NOW.minusSeconds(5));
    }

    @Test
    void uploadCleanupIsIdempotentWhenStorageDeleteFailsAndRetriesLater() throws Exception {
        QaAttachmentUploadEntity upload = new QaAttachmentUploadEntity(UPLOAD, SESSION, UUID.randomUUID(), UUID.randomUUID(), OBJECT, 12, "notes.pdf", "application/pdf", "SHA-256", "a".repeat(64), "spec", NOW.minusSeconds(4000), NOW.minusSeconds(5000));
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", "application/pdf", NOW.minusSeconds(5000));
        when(uploads.findUnconfirmedExpired(any(), eq(QaAttachmentObjectState.DELETED), any(Pageable.class)))
                .thenReturn(List.of(upload));
        when(uploads.findLockedById(UPLOAD)).thenReturn(Optional.of(upload));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        org.mockito.Mockito.doThrow(new java.io.IOException("temporary"))
                .doNothing().when(storage).delete("prefix/key");

        assertThat(cleanup.cleanupExpiredUploads(NOW, 10)).isZero();
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.CLEANUP_PENDING);
        assertThat(cleanup.cleanupExpiredUploads(NOW, 10)).isEqualTo(1);
        assertThat(object.objectState()).isEqualTo(QaAttachmentObjectState.DELETED);
        verify(storage, org.mockito.Mockito.times(2)).delete("prefix/key");
    }
}
