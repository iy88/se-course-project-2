package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
import io.github.iy88.project2.contracts.course.ContentImageExtractor;
import io.github.iy88.project2.contracts.course.ContentTextExtractor;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
    private final Map<UUID, QaAttachmentObjectEntity> objectStore = new LinkedHashMap<>();
    private final QaAttachmentTasks tasks = mock(QaAttachmentTasks.class);
    private final QaAttachmentCleanup cleanup = new QaAttachmentCleanup(mock(QaAttachmentUploadRepository.class),
            objects, attachments, extractions, segments, images, storage, transactionManager);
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
        when(extractions.findLockedById(any()))
                .thenAnswer(call -> Optional.ofNullable(extractionStore.get(call.getArgument(0))));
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
        when(objects.save(any(QaAttachmentObjectEntity.class))).thenAnswer(call -> {
            QaAttachmentObjectEntity entity = call.getArgument(0);
            objectStore.put(entity.id(), entity);
            return entity;
        });
        when(objects.findById(any())).thenAnswer(call -> Optional.ofNullable(objectStore.get(call.getArgument(0))));
        when(objects.findLocked(any())).thenAnswer(call -> Optional.ofNullable(objectStore.get(call.getArgument(0))));
        when(storage.allocateDerivedKey(any()))
                .thenAnswer(call -> "prefix/derived/" + call.getArgument(0));
        when(storage.probe("prefix/key")).thenReturn(Optional.of(metadata(null)));
        service = service(null, Clock.fixed(NOW, ZoneOffset.UTC));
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
            assertThat(segment.objectId()).isEqualTo(OBJECT);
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
    void readyCacheCannotSupplyTextAtEarlierOssExpiryWhileOriginalStillExists() throws Exception {
        QaAttachmentEntity attachment = readyTextAttachment();
        when(storage.probe("prefix/key")).thenReturn(Optional.of(metadata(NOW)));

        var expired = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(expired.textSegments()).isEmpty();
        assertThat(expired.images()).isEmpty();
        assertThat(expired.missing()).extracting(QaMediaPort.MissingMedia::reason)
                .containsExactly("ATTACHMENT_EXPIRED");
        assertThat(attachment.expiresAt()).isEqualTo(NOW);
        verify(storage).read("prefix/key", TEXT.length);
        verify(tasks).cleanupAttachment(ATTACHMENT, NOW);
    }

    @Test
    void readyCacheCannotSupplyTextDuringTransientOssFailureOrConfirmedAbsence() throws Exception {
        QaAttachmentEntity attachment = readyTextAttachment();
        when(storage.probe("prefix/key")).thenThrow(new IOException("unavailable"));

        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("STORAGE_UNAVAILABLE");
                });
        assertThat(attachment.objectMissingAt()).isNull();
        assertThat(attachment.expiresAt()).isEqualTo(NOW.plusSeconds(3600));

        doAnswer(call -> Optional.empty()).when(storage).probe("prefix/key");
        var missing = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());
        assertThat(missing.textSegments()).isEmpty();
        assertThat(missing.missing()).extracting(QaMediaPort.MissingMedia::reason)
                .containsExactly("ATTACHMENT_EXPIRED");
        verify(storage).read("prefix/key", TEXT.length);
    }

    @Test
    void directImagePersistsOriginalBindingAndReturnsInlineBytes() throws Exception {
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "diagram.png", "image/png", png.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("image/png", png);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", png.length)).thenReturn(Optional.of(png));

        var media = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(media.images()).singleElement().satisfies(image -> {
            assertThat(image.attachmentId()).isEqualTo(ATTACHMENT);
            assertThat(image.objectId()).isEqualTo(OBJECT);
            assertThat(image.mediaType()).isEqualTo("image/png");
            assertThat(image.locator()).isEqualTo("file=diagram.png");
            assertThat(image.content()).containsExactly(png);
        });
        assertThat(media.textSegments()).singleElement().satisfies(segment -> {
            assertThat(segment.objectId()).isEqualTo(OBJECT);
            assertThat(segment.text()).isEqualTo("diagram.png");
        });
        assertThat(imageStore.values()).singleElement().satisfies(image -> {
            assertThat(image.kind()).isEqualTo("ORIGINAL");
            assertThat(image.objectId()).isEqualTo(OBJECT);
        });
    }

    @Test
    void derivedImagesKeepOrderLocatorAndRealObjectIds() throws Exception {
        byte[] pdf = "%PDF-1.7\nbody".getBytes(StandardCharsets.UTF_8);
        byte[] first = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1, 1};
        byte[] second = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 2, 2};
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity original = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(original));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(original));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        ContentImageExtractor imageExtractor = mock(ContentImageExtractor.class);
        when(imageExtractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentImageExtractor.Result(List.of(
                        new ContentImageExtractor.ExtractedImage("PAGE", "p=2", 1, "image/png", first, checksum(first)),
                        new ContentImageExtractor.ExtractedImage("PAGE", "p=3", 2, "image/png", second, checksum(second)))));
        when(extractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test", "1", List.of(new ContentTextExtractor.Unit("PAGE", "p=2", "page two"))));
        service = service(imageExtractor, Clock.fixed(NOW, ZoneOffset.UTC));
        List<UUID> savedIds = new ArrayList<>();
        when(objects.save(any(QaAttachmentObjectEntity.class))).thenAnswer(call -> {
            QaAttachmentObjectEntity entity = call.getArgument(0);
            objectStore.put(entity.id(), entity);
            if (!entity.id().equals(OBJECT) && !savedIds.contains(entity.id())) {
                savedIds.add(entity.id());
            }
            return entity;
        });
        when(storage.read(anyString(), any(Long.class))).thenAnswer(call -> {
            String key = call.getArgument(0);
            if (key.equals("prefix/key")) {
                return Optional.of(pdf);
            }
            for (int index = 0; index < savedIds.size(); index++) {
                if (key.equals("prefix/derived/" + savedIds.get(index))) {
                    return Optional.of(index == 0 ? first : second);
                }
            }
            return Optional.empty();
        });

        var media = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(savedIds).hasSize(2);
        assertThat(media.images()).hasSize(2);
        assertThat(media.images().get(0).objectId()).isEqualTo(savedIds.get(0));
        assertThat(media.images().get(1).objectId()).isEqualTo(savedIds.get(1));
        assertThat(media.images()).extracting(QaMediaPort.InlineMedia::locator)
                .containsExactly("p=2", "p=3");
        assertThat(media.images().get(0).imageId()).isNotEqualTo(media.images().get(0).objectId());
        assertThat(media.textSegments()).extracting(QaMediaPort.TextSegment::objectId)
                .containsOnly(OBJECT);
        assertThat(imageStore.values()).extracting(QaAttachmentImageEntity::ordinal).containsExactly(0, 1);
        assertThat(imageStore.values()).extracting(QaAttachmentImageEntity::objectId)
                .containsExactly(savedIds.get(0), savedIds.get(1));
        verify(storage, times(2)).put(anyString(), any(), any());
    }

    @Test
    void secondDerivedPutFailureCleansRegisteredObjectsAndMarksRetryableFailure() throws Exception {
        byte[] pdf = "%PDF-1.7\nbody".getBytes(StandardCharsets.UTF_8);
        byte[] first = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1};
        byte[] second = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 2};
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity original = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(original));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(original));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        ContentImageExtractor imageExtractor = mock(ContentImageExtractor.class);
        when(imageExtractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentImageExtractor.Result(List.of(
                        new ContentImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png", first, checksum(first)),
                        new ContentImageExtractor.ExtractedImage("PAGE", "p=2", 2, "image/png", second, checksum(second)))));
        when(extractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test", "1", List.of()));
        service = service(imageExtractor, Clock.fixed(NOW, ZoneOffset.UTC));
        AtomicInteger puts = new AtomicInteger();
        doAnswer(call -> {
            if (puts.incrementAndGet() == 2) {
                throw new IOException("second put failed");
            }
            return null;
        }).when(storage).put(anyString(), any(), any());

        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        assertThat(objectStore.values()).hasSize(2);
        assertThat(objectStore.values()).extracting(QaAttachmentObjectEntity::objectState)
                .containsOnly(QaAttachmentObjectState.DELETED);
        verify(storage, times(2)).delete(anyString());
        assertThat(extractionStore.values()).singleElement().satisfies(extraction -> {
            assertThat(extraction.extractionStatus()).isEqualTo(QaAttachmentExtractionState.FAILED);
            assertThat(extraction.retryable()).isTrue();
            assertThat(extraction.failureCode()).isEqualTo("DERIVED_STORAGE_FAILED");
        });
        assertThat(imageStore).isEmpty();
    }

    @Test
    void publishFailureCleansStagedObjectsAndMarksRetryableFailure() throws Exception {
        byte[] pdf = "%PDF-1.7\nbody".getBytes(StandardCharsets.UTF_8);
        byte[] first = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1};
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity original = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(original));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(original));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        ContentImageExtractor imageExtractor = mock(ContentImageExtractor.class);
        when(imageExtractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentImageExtractor.Result(List.of(
                        new ContentImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png", first, checksum(first)))));
        when(extractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test", "1", List.of(new ContentTextExtractor.Unit("PAGE", "p=1", "text"))));
        AtomicInteger derivedLocks = new AtomicInteger();
        when(objects.findLocked(any())).thenAnswer(call -> {
            UUID id = call.getArgument(0);
            if (id.equals(OBJECT)) {
                return Optional.of(original);
            }
            if (derivedLocks.incrementAndGet() == 3) {
                throw new IllegalStateException("publish transaction failed");
            }
            return Optional.ofNullable(objectStore.get(id));
        });
        service = service(imageExtractor, Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(503));

        assertThat(objectStore.values()).singleElement()
                .extracting(QaAttachmentObjectEntity::objectState)
                .isEqualTo(QaAttachmentObjectState.DELETED);
        verify(storage).delete(anyString());
        assertThat(extractionStore.values()).singleElement().satisfies(extraction -> {
            assertThat(extraction.extractionStatus()).isEqualTo(QaAttachmentExtractionState.FAILED);
            assertThat(extraction.retryable()).isTrue();
            assertThat(extraction.failureCode()).isEqualTo("EXTRACTION_PUBLISH_FAILED");
        });
    }

    @Test
    void emptyResultIsReadyButPermanentFailureIsReportedAsMissing() throws Exception {
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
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
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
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
    void exhaustedRetriesBecomePermanentMissingWithoutCallingExtractor() throws Exception {
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        QaAttachmentExtractionEntity existing = new QaAttachmentExtractionEntity(UUID.randomUUID(), ATTACHMENT, checksum(pdf), QaAttachmentExtractionService.EXTRACTOR_VERSION, NOW.minusSeconds(100));
        existing.claim(NOW.minusSeconds(90), UUID.randomUUID());
        existing.failed("EXTRACTION_FAILED", true, NOW.minusSeconds(80));
        existing.claim(NOW.minusSeconds(70), UUID.randomUUID());
        existing.failed("EXTRACTION_FAILED", true, NOW.minusSeconds(60));
        existing.claim(NOW.minusSeconds(50), UUID.randomUUID());
        existing.failed("EXTRACTION_FAILED", true, NOW.minusSeconds(40));
        extractionStore.put(existing.id(), existing);

        var media = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(media.missing()).singleElement()
                .extracting(QaMediaPort.MissingMedia::reason).isEqualTo("ATTACHMENT_EXTRACTION_FAILED");
        assertThat(existing.retryable()).isFalse();
        verify(extractor, never()).extract(any(), any(), any());
    }

    @Test
    void expiredAttachmentIsNotExtracted() throws Exception {
        QaAttachmentEntity expired = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.txt", "text/plain", TEXT.length, NOW.minusSeconds(4000), NOW.minusSeconds(1));
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(expired));

        var media = service.prepareMedia(ACTOR, SESSION,
                List.of(new QaPorts.AttachmentRef(ATTACHMENT, "notes.txt", "text/plain", TEXT.length, NOW.minusSeconds(1), false, UUID.randomUUID())), budget());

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

    @Test
    void expiredDuringPublishRejectsLateResultAndCleansDerivedObjects() throws Exception {
        byte[] pdf = "%PDF-1.7\nbody".getBytes(StandardCharsets.UTF_8);
        byte[] derived = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1};
        MutableClock clock = new MutableClock(NOW);
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "deck.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(20));
        QaAttachmentObjectEntity original = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(original));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(original));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        ContentImageExtractor imageExtractor = mock(ContentImageExtractor.class);
        when(imageExtractor.extract("deck.pdf", "application/pdf", pdf)).thenAnswer(call -> {
            clock.advance(Duration.ofSeconds(30));
            return new ContentImageExtractor.Result(List.of(
                    new ContentImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png", derived, checksum(derived))));
        });
        when(extractor.extract("deck.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test", "1", List.of()));
        service = service(imageExtractor, clock);

        var media = service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());

        assertThat(media.missing()).singleElement()
                .extracting(QaMediaPort.MissingMedia::reason).isEqualTo("ATTACHMENT_EXPIRED");
        assertThat(objectStore.values()).singleElement()
                .extracting(QaAttachmentObjectEntity::objectState)
                .isEqualTo(QaAttachmentObjectState.DELETED);
        verify(storage).delete(anyString());
        assertThat(extractionStore.values()).singleElement().satisfies(extraction -> {
            assertThat(extraction.extractionStatus()).isEqualTo(QaAttachmentExtractionState.FAILED);
            assertThat(extraction.failureCode()).isEqualTo("ATTACHMENT_EXPIRED");
        });
        assertThat(imageStore).isEmpty();
    }

    @Test
    void staleLeaseTakeoverPublishesAndLateWorkerCannotOverwrite() throws Exception {
        byte[] pdf = "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8);
        MutableClock clock = new MutableClock(NOW);
        QaAttachmentEntity attachment = new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.pdf", "application/pdf", pdf.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
        QaAttachmentObjectEntity object = object("application/pdf", pdf);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", pdf.length)).thenReturn(Optional.of(pdf));
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(extractor.extract(any(), any(), any())).thenAnswer(call -> {
            if (calls.incrementAndGet() == 1) {
                firstEntered.countDown();
                releaseFirst.await(5, TimeUnit.SECONDS);
            }
            return new ContentTextExtractor.Result("test", "1", List.of(new ContentTextExtractor.Unit("PAGE", "p=1", "result")));
        });
        QaAttachmentExtractionService first = service(null, clock);
        QaAttachmentExtractionService second = service(null, clock);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> late = pool.submit(() -> first.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()));
            assertThat(firstEntered.await(5, TimeUnit.SECONDS)).isTrue();
            clock.advance(Duration.ofSeconds(90));
            var active = extractionStore.values().iterator().next();
            active.renewLease(clock.instant());
            clock.advance(Duration.ofSeconds(90));
            assertThatThrownBy(() -> second.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()))
                    .isInstanceOfSatisfying(QaAttachmentFailure.class,
                            failure -> assertThat(failure.statusCode()).isEqualTo(503));
            assertThat(active.attempt()).isEqualTo(1);
            clock.advance(Duration.ofSeconds(30));
            var current = second.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget());
            assertThat(current.textSegments()).singleElement()
                    .extracting(QaMediaPort.TextSegment::text).isEqualTo("result");
            releaseFirst.countDown();
            assertThatThrownBy(() -> late.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(QaAttachmentFailure.class)
                    .satisfies(error -> assertThat(((QaAttachmentFailure) error.getCause()).statusCode())
                            .isEqualTo(503));
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
        assertThat(extractionStore.values()).singleElement().satisfies(extraction -> {
            assertThat(extraction.extractionStatus()).isEqualTo(QaAttachmentExtractionState.READY);
            assertThat(extraction.attempt()).isEqualTo(2);
        });
        assertThat(segmentStore).hasSize(1);
    }

    private QaAttachmentExtractionService service(ContentImageExtractor imageExtractor, Clock clock) {
        var lifecycle = new QaAttachmentLifecycle(attachments, storage, tasks, transactionManager, objects);
        return new QaAttachmentExtractionService(attachments, objects, extractions, segments, images, storage,
                lifecycle, tasks, cleanup, extractor, imageExtractor, transactionManager, clock);
    }

    private QaAttachmentEntity readyTextAttachment() throws IOException {
        QaAttachmentEntity attachment = attachment("text/plain");
        QaAttachmentObjectEntity object = object("text/plain", TEXT);
        when(attachments.findByIdAndSessionId(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(attachments.findLocked(ATTACHMENT, SESSION)).thenReturn(Optional.of(attachment));
        when(objects.findById(OBJECT)).thenReturn(Optional.of(object));
        when(objects.findLocked(OBJECT)).thenReturn(Optional.of(object));
        when(storage.read("prefix/key", TEXT.length)).thenReturn(Optional.of(TEXT));
        assertThat(service.prepareMedia(ACTOR, SESSION, List.of(ref(attachment)), budget()).textSegments())
                .hasSize(1);
        return attachment;
    }

    private static QaAttachmentStorage.ObjectMeta metadata(Instant expiresAt) {
        return new QaAttachmentStorage.ObjectMeta(TEXT.length, "text/plain", NOW.minusSeconds(10), expiresAt);
    }

    private static QaAttachmentEntity attachment(String mediaType) {
        return new QaAttachmentEntity(ATTACHMENT, SESSION, OBJECT, "notes.txt", mediaType, TEXT.length, NOW.minusSeconds(10), NOW.plusSeconds(3600));
    }

    private static QaAttachmentObjectEntity object(String mediaType, byte[] content) {
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(OBJECT, "prefix/key", mediaType, NOW.minusSeconds(10));
        object.confirm(content.length, checksum(content), mediaType);
        return object;
    }

    private static QaPorts.AttachmentRef ref(QaAttachmentEntity attachment) {
        return new QaPorts.AttachmentRef(attachment.id(), attachment.filename(), attachment.mediaType(), attachment.sizeBytes(), attachment.expiresAt(), true, attachment.objectId());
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

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        void advance(Duration duration) {
            now.updateAndGet(value -> value.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
