package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
import io.github.iy88.project2.contracts.course.ContentTextExtractor;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class QaAttachmentExtractionServiceTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000031");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000032");
    private static final UUID ATTACHMENT = UUID.fromString("00000000-0000-4000-8000-000000000033");
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000034");
    private static final Instant NOW = Instant.parse("2026-12-21T05:00:00Z");
    private static final byte[] TEXT = "hello world".getBytes(StandardCharsets.UTF_8);

    private final QaAttachmentRepository attachments = mock(QaAttachmentRepository.class);
    private final QaAttachmentObjectRepository objects = mock(QaAttachmentObjectRepository.class);
    private final QaAttachmentExtractionRepository extractions = mock(QaAttachmentExtractionRepository.class);
    private final QaAttachmentTextSegmentRepository segments = mock(QaAttachmentTextSegmentRepository.class);
    private final QaAttachmentImageRepository images = mock(QaAttachmentImageRepository.class);
    private final QaAttachmentStorage storage = mock(QaAttachmentStorage.class);
    private final ContentTextExtractor extractor = mock(ContentTextExtractor.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final Map<UUID, QaAttachmentExtractionEntity> extractionStore = new LinkedHashMap<>();
    private final Map<UUID, QaAttachmentTextSegmentEntity> segmentStore = new LinkedHashMap<>();
    private final Map<UUID, QaAttachmentImageEntity> imageStore = new LinkedHashMap<>();
    private QaAttachmentExtractionService service;

    @BeforeEach
    void setup() throws Exception {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        when(extractions.save(any())).thenAnswer(call -> {
            QaAttachmentExtractionEntity entity = call.getArgument(0);
            extractionStore.put(entity.id(), entity);
            return entity;
        });
        when(extractions.findById(any())).thenAnswer(call -> Optional.ofNullable(extractionStore.get(call.getArgument(0))));
        when(extractions.findByAttachmentIdAndOriginalChecksumAndExtractorVersion(any(), any(), any()))
                .thenAnswer(call -> extractionStore.values().stream()
                        .filter(entity -> entity.attachmentId().equals(call.getArgument(0))
                                && entity.originalChecksum().equals(call.getArgument(1))
                                && entity.extractorVersion().equals(call.getArgument(2)))
                        .findFirst());
        when(extractions.findLocked(any(), any(), any())).thenAnswer(call -> extractionStore.values().stream()
                .filter(entity -> entity.attachmentId().equals(call.getArgument(0))
                        && entity.originalChecksum().equals(call.getArgument(1))
                        && entity.extractorVersion().equals(call.getArgument(2)))
                .findFirst());
        when(extractions.findLockedById(any())).thenAnswer(call -> Optional.ofNullable(extractionStore.get(call.getArgument(0))));
        when(extractions.findByAttachmentId(any())).thenAnswer(call -> extractionStore.values().stream()
                .filter(entity -> entity.attachmentId().equals(call.getArgument(0))).toList());
        when(segments.save(any())).thenAnswer(call -> {
            QaAttachmentTextSegmentEntity entity = call.getArgument(0);
            segmentStore.put(entity.id(), entity);
            return entity;
        });
        when(segments.findByExtractionIdOrderByOrdinalAsc(any())).thenAnswer(call -> segmentStore.values().stream()
                .filter(entity -> entity.extractionId().equals(call.getArgument(0))).toList());
        when(images.save(any())).thenAnswer(call -> {
            QaAttachmentImageEntity entity = call.getArgument(0);
            imageStore.put(entity.id(), entity);
            return entity;
        });
        when(images.findByExtractionIdOrderByOrdinalAsc(any())).thenAnswer(call -> imageStore.values().stream()
                .filter(entity -> entity.extractionId().equals(call.getArgument(0))).toList());
        doAnswer(call -> null).when(segments).deleteByExtractionId(any());
        doAnswer(call -> null).when(images).deleteByExtractionId(any());
        service = new QaAttachmentExtractionService(attachments, objects, extractions, segments, images, storage,
                extractor, transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void textAttachmentExtractsOnceThenReusesReadyResult() throws Exception {
        QaAttachmentEntity attachment = attachment("text/plain");
        QaAttachmentObjectEntity object = object("text/plain", TEXT);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", TEXT.length)).thenReturn(Optional.of(TEXT));

        var first = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());
        var second = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(first.textSegments()).singleElement().satisfies(segment -> {
            assertThat(segment.attachmentId()).isEqualTo(ATTACHMENT);
            assertThat(segment.filename()).isEqualTo("notes.txt");
            assertThat(segment.text()).isEqualTo("hello world");
        });
        assertThat(first.missing()).isEmpty();
        assertThat(second.textSegments()).hasSize(1);
        verify(extractor, never()).extract(any(), any(), any());
        assertThat(extractionStore.values()).singleElement()
                .satisfies(extraction -> assertThat(extraction.extractionStatus())
                        .isEqualTo(QaAttachmentExtractionState.READY));
    }

    @Test
    void directImagePersistsOriginalBindingAndReturnsInlineBytes() throws Exception {
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        QaAttachmentEntity attachment = attachment("image/png");
        attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "diagram.png", "image/png", png.length,
                NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("image/png", png);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", png.length)).thenReturn(Optional.of(png));

        var media = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(media.images()).singleElement().satisfies(image -> {
            assertThat(image.attachmentId()).isEqualTo(ATTACHMENT);
            assertThat(image.mediaType()).isEqualTo("image/png");
            assertThat(image.locator()).isEqualTo("file=diagram.png");
            assertThat(image.content()).containsExactly(png);
        });
        assertThat(media.textSegments()).singleElement().extracting(QaMediaPort.TextSegment::text)
                .isEqualTo("diagram.png");
        assertThat(imageStore.values()).singleElement().satisfies(image -> {
            assertThat(image.kind()).isEqualTo("ORIGINAL");
            assertThat(image.objectId()).isEqualTo(OBJECT);
        });
    }

    @Test
    void emptyResultIsReadyButPermanentFailureIsReportedAsMissing() throws Exception {
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
        QaAttachmentEntity attachment = attachment("application/pdf");
        attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", pdf.length,
                NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        when(extractor.extract("notes.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test", "1", List.of()));

        var empty = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());
        assertThat(empty.textSegments()).isEmpty();
        assertThat(empty.missing()).isEmpty();
        assertThat(extractionStore.values()).singleElement()
                .satisfies(extraction -> assertThat(extraction.extractionStatus())
                        .isEqualTo(QaAttachmentExtractionState.READY));

        extractionStore.clear();
        when(extractor.extract("notes.pdf", "application/pdf", pdf))
                .thenThrow(new ContentExtractionException("Corrupt pdf.", false));
        var failed = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());
        assertThat(failed.missing()).singleElement()
                .extracting(QaMediaPort.MissingMedia::reason)
                .isEqualTo("ATTACHMENT_EXTRACTION_FAILED");
        assertThat(extractionStore.values()).singleElement()
                .satisfies(extraction -> assertThat(extraction.extractionStatus())
                        .isEqualTo(QaAttachmentExtractionState.FAILED));
    }

    @Test
    void retryableFailureThrowsUnavailableAndRecentClaimIsNotDuplicated() throws Exception {
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf",
                "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        when(extractor.extract("notes.pdf", "application/pdf", pdf))
                .thenThrow(new ContentExtractionException("Temporary.", true));

        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
        assertThat(extractionStore.values()).singleElement()
                .satisfies(extraction -> assertThat(extraction.extractionStatus())
                        .isEqualTo(QaAttachmentExtractionState.FAILED));

        QaAttachmentExtractionEntity existing = extractionStore.values().iterator().next();
        existing.claim(NOW, UUID.randomUUID());
        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
        verify(extractor).extract("notes.pdf", "application/pdf", pdf);
    }

    @Test
    void expiredAttachmentIsNotExtracted() throws Exception {
        QaAttachmentEntity expired = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.txt", "text/plain",
                TEXT.length, NOW.minusSeconds(4000), NOW.minusSeconds(1));
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(expired));

        var media = service.prepareMedia(ACTOR, SESSION,
                List.of(new QaPorts.AttachmentRef(ATTACHMENT, "notes.txt", "text/plain", TEXT.length,
                        NOW.minusSeconds(1), false)), budget());

        assertThat(media.missing()).singleElement()
                .extracting(QaMediaPort.MissingMedia::reason).isEqualTo("ATTACHMENT_EXPIRED");
        verify(storage, never()).read(anyString(), any(Long.class));
        verify(extractor, never()).extract(any(), any(), any());
    }

    @Test
    void storageReadFailureLeavesRetryableFailedState() throws Exception {
        QaAttachmentEntity attachment = attachment("text/plain");
        QaAttachmentObjectEntity object = object("text/plain", TEXT);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", TEXT.length)).thenThrow(new IOException("unavailable"));

        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));
        assertThat(extractionStore.values()).singleElement().satisfies(extraction -> {
            assertThat(extraction.extractionStatus()).isEqualTo(QaAttachmentExtractionState.FAILED);
            assertThat(extraction.retryable()).isTrue();
        });
    }

    private static QaAttachmentEntity attachment(String mediaType) {
        return new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.txt", mediaType, TEXT.length,
                NOW.minusSeconds(10), NOW.plusSeconds(3600));
    }

    private static QaAttachmentObjectEntity object(String mediaType, byte[] content) {
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", mediaType,
                NOW.minusSeconds(10));
        object.confirm(content.length, checksum(content), mediaType);
        return object;
    }

    private static QaPorts.AttachmentRef ref(QaAttachmentEntity attachment) {
        return new QaPorts.AttachmentRef(attachment.id(), attachment.filename(), attachment.mediaType(),
                attachment.sizeBytes(), attachment.expiresAt(), true);
    }

    private static QaMediaPort.MediaBudget budget() {
        return new QaMediaPort.MediaBudget(8, 1024 * 1024, 4 * 1024 * 1024);
    }

    private static String checksum(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
