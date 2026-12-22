package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
import io.github.iy88.project2.contracts.course.ContentImageExtractor;
import io.github.iy88.project2.contracts.course.ContentTextExtractor;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * On-demand extraction of temporary QA attachments. Extraction runs only in the generation
 * worker, outside database transactions; the READY result, text segments and image manifest are
 * published together only when the claim epoch and the current attachment still match.
 */
@Service
public class QaAttachmentExtractionService {
    private static final Logger LOG = LoggerFactory.getLogger(QaAttachmentExtractionService.class);
    static final String EXTRACTOR_VERSION = "2";
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration CLAIM_TIMEOUT = Duration.ofSeconds(120);

    private final QaAttachmentRepository attachments;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentExtractionRepository extractions;
    private final QaAttachmentTextSegmentRepository segments;
    private final QaAttachmentImageRepository images;
    private final QaAttachmentStorage storage;
    private final ContentTextExtractor extractor;
    private final ContentImageExtractor imageExtractor;
    private final TransactionTemplate transactions;
    private final TransactionTemplate noTx;
    private final Clock clock;

    @Autowired
    public QaAttachmentExtractionService(QaAttachmentRepository attachments,
            QaAttachmentObjectRepository objects, QaAttachmentExtractionRepository extractions,
            QaAttachmentTextSegmentRepository segments, QaAttachmentImageRepository images,
            QaAttachmentStorage storage, ContentTextExtractor extractor,
            ObjectProvider<ContentImageExtractor> imageExtractors,
            PlatformTransactionManager transactionManager, Clock clock) {
        this(attachments, objects, extractions, segments, images, storage, extractor,
                imageExtractors.getIfAvailable(), transactionManager, clock);
    }

    QaAttachmentExtractionService(QaAttachmentRepository attachments,
            QaAttachmentObjectRepository objects, QaAttachmentExtractionRepository extractions,
            QaAttachmentTextSegmentRepository segments, QaAttachmentImageRepository images,
            QaAttachmentStorage storage, ContentTextExtractor extractor,
            ContentImageExtractor imageExtractor, PlatformTransactionManager transactionManager,
            Clock clock) {
        this.attachments = attachments;
        this.objects = objects;
        this.extractions = extractions;
        this.segments = segments;
        this.images = images;
        this.storage = storage;
        this.extractor = extractor;
        this.imageExtractor = imageExtractor;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.noTx = new TransactionTemplate(transactionManager);
        this.noTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        this.clock = clock;
    }

    /** Resolves the ordered attachments for one model request, extracting on demand if needed. */
    public QaMediaPort.PreparedMedia prepareMedia(UUID actorId, UUID sessionId,
            List<QaPorts.AttachmentRef> refs, QaMediaPort.MediaBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (refs == null || refs.isEmpty()) {
            return QaMediaPort.PreparedMedia.empty();
        }
        List<QaMediaPort.InlineMedia> outputImages = new ArrayList<>();
        List<QaMediaPort.TextSegment> outputTexts = new ArrayList<>();
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
        long totalImageBytes = 0;
        for (QaPorts.AttachmentRef ref : refs) {
            if (ref == null) {
                continue;
            }
            AttachmentMedia part = readAttachmentMedia(ref, sessionId, budget, outputImages.size(), totalImageBytes);
            outputImages.addAll(part.images());
            outputTexts.addAll(part.texts());
            missing.addAll(part.missing());
            totalImageBytes += part.images().stream().mapToLong(image -> image.content().length).sum();
        }
        return new QaMediaPort.PreparedMedia(outputImages, outputTexts, missing);
    }

    private AttachmentMedia readAttachmentMedia(QaPorts.AttachmentRef ref, UUID sessionId,
            QaMediaPort.MediaBudget budget, int existingImageCount, long existingImageBytes) {
        AvailableSource source = availableSource(ref, sessionId, clock.instant());
        if (source == null) {
            return AttachmentMedia.expired(ref.attachmentId());
        }
        QaAttachmentEntity attachment = source.attachment();
        Extracted extracted;
        try {
            extracted = ensureReady(sessionId, attachment, source.object());
        } catch (QaAttachmentExtractionFailure failure) {
            if (failure.retryable()) {
                throw QaAttachmentFailure.unavailable();
            }
            String reason = "ATTACHMENT_EXPIRED".equals(failure.failureCode())
                    || "ATTACHMENT_MISSING".equals(failure.failureCode())
                    ? "ATTACHMENT_EXPIRED" : "ATTACHMENT_EXTRACTION_FAILED";
            return AttachmentMedia.missing(ref.attachmentId(), null, reason);
        } catch (QaAttachmentFailure failure) {
            if (failure.statusCode() >= 500) {
                throw QaAttachmentFailure.unavailable();
            }
            return AttachmentMedia.expired(ref.attachmentId());
        }
        List<QaMediaPort.TextSegment> texts = new ArrayList<>();
        for (var segment : extracted.segments()) {
            texts.add(new QaMediaPort.TextSegment(attachment.id(), attachment.objectId(), attachment.filename(),
                    segment.text()));
        }
        List<QaMediaPort.InlineMedia> images = new ArrayList<>();
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
        long totalBytes = existingImageBytes;
        for (var image : extracted.images()) {
            QaAttachmentObjectEntity imageObject = objects.findById(image.objectId()).orElse(null);
            String budgetReason = imageBudgetReason(imageObject, budget, existingImageCount + images.size(),
                    totalBytes);
            if (budgetReason != null) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, image.id(), budgetReason));
                continue;
            }
            long size = imageObject.sizeBytes();
            byte[] content = readVerifiedDerivedImage(imageObject, image.checksum(), ref.attachmentId(), image.id(),
                    missing);
            if (content == null) {
                continue;
            }
            images.add(new QaMediaPort.InlineMedia(image.id(), imageObject.id(), attachment.id(), null, null, null,
                    image.mediaType(), image.unitRef(), content));
            totalBytes += size;
        }
        return new AttachmentMedia(images, texts, missing);
    }

    private static String imageBudgetReason(QaAttachmentObjectEntity imageObject, QaMediaPort.MediaBudget budget,
            int currentImageCount, long totalBytes) {
        if (imageObject == null || imageObject.objectState() != QaAttachmentObjectState.CONFIRMED
                || imageObject.sizeBytes() == null) {
            return "MEDIA_IMAGE_MISSING";
        }
        if (imageObject.sizeBytes() > budget.maxItemBytes()) {
            return "MEDIA_ITEM_TOO_LARGE";
        }
        if (currentImageCount >= budget.maxItems() || totalBytes + imageObject.sizeBytes() > budget.maxTotalBytes()) {
            return "MEDIA_BUDGET_EXCEEDED";
        }
        return null;
    }

    private byte[] readVerifiedDerivedImage(QaAttachmentObjectEntity imageObject, String expectedChecksum,
            UUID attachmentId, UUID imageId, List<QaMediaPort.MissingMedia> missing) {
        Optional<byte[]> content;
        try {
            content = storage.read(imageObject.immutableKey(), imageObject.sizeBytes());
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (expectedChecksum == null || content.isEmpty() || content.get().length == 0
                || !checksum(content.get()).equalsIgnoreCase(expectedChecksum)) {
            missing.add(new QaMediaPort.MissingMedia(attachmentId, null, imageId, "MEDIA_IMAGE_MISSING"));
            return null;
        }
        return content.get();
    }

    private AvailableSource availableSource(QaPorts.AttachmentRef ref, UUID sessionId, Instant now) {
        if (ref.expiresAt() != null && !ref.expiresAt().isAfter(now)) {
            return null;
        }
        QaAttachmentEntity attachment = attachments.findByIdAndSessionId(ref.attachmentId(), sessionId)
                .orElse(null);
        if (attachment == null || !attachment.availableAt(now)) {
            return null;
        }
        QaAttachmentObjectEntity object = objects.findById(attachment.objectId()).orElse(null);
        if (object == null || object.objectState() != QaAttachmentObjectState.CONFIRMED
                || object.checksum() == null) {
            return null;
        }
        return new AvailableSource(attachment, object);
    }

    private Extracted ensureReady(UUID sessionId, QaAttachmentEntity attachment,
            QaAttachmentObjectEntity object) {
        Extracted reusable = findReusableReady(attachment.id(), object.checksum());
        if (reusable != null) {
            return reusable;
        }
        Claim claim = transactions.execute(status ->
                claimInTx(attachment.id(), sessionId, object.checksum(), clock.instant()));
        if (claim == null) {
            throw new QaAttachmentExtractionFailure("EXTRACTION_CLAIM", "Extraction could not be claimed.", true);
        }
        if (claim.ready()) {
            return loadReady(claim.extractionId());
        }
        byte[] bytes = readOriginalBytes(attachment, object, claim);
        ExtractionOutput result = runExtractor(attachment, bytes, claim);
        List<StagedDerived> staged = stageDerivedObjects(claim, attachment, result.images());
        publishStaged(claim, sessionId, result, staged);
        return loadReady(claim.extractionId());
    }

    private Extracted findReusableReady(UUID attachmentId, String checksum) {
        QaAttachmentExtractionEntity existing = extractions
                .findByAttachmentIdAndOriginalChecksumAndExtractorVersion(attachmentId, checksum,
                        EXTRACTOR_VERSION)
                .orElse(null);
        if (existing == null) {
            return null;
        }
        if (existing.ready()) {
            return loadReady(existing.id());
        }
        if (existing.extractionStatus() == QaAttachmentExtractionState.FAILED && !existing.retryable()) {
            throw new QaAttachmentExtractionFailure(existing.failureCode(), "Extraction failed.", false);
        }
        return null;
    }

    private byte[] readOriginalBytes(QaAttachmentEntity attachment, QaAttachmentObjectEntity object, Claim claim) {
        Instant now = clock.instant();
        byte[] bytes;
        try {
            Optional<byte[]> stored = storage.read(object.immutableKey(), attachment.sizeBytes());
            if (stored.isEmpty()) {
                markAttachmentMissing(attachment.id(), attachment.sessionId(), object.id(), now);
                markFailed(claim, "ATTACHMENT_MISSING", false, now);
                throw new QaAttachmentExtractionFailure("ATTACHMENT_MISSING", "The attachment is missing.", false);
            }
            bytes = stored.get();
        } catch (IOException unavailable) {
            markFailed(claim, "STORAGE_UNAVAILABLE", true, now);
            throw new QaAttachmentExtractionFailure("STORAGE_UNAVAILABLE", "Storage is unavailable.", true);
        }
        if (bytes.length != attachment.sizeBytes()) {
            markFailed(claim, "ATTACHMENT_CORRUPT", false, now);
            throw new QaAttachmentExtractionFailure("ATTACHMENT_CORRUPT", "The attachment is corrupt.", false);
        }
        return bytes;
    }

    private ExtractionOutput runExtractor(QaAttachmentEntity attachment, byte[] bytes, Claim claim) {
        ExtractionOutput result;
        try {
            result = extract(attachment, bytes);
        } catch (ContentExtractionException failure) {
            markFailed(claim, "EXTRACTION_FAILED", failure.retryable(), clock.instant());
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", failure.getMessage(), failure.retryable());
        } catch (RuntimeException failure) {
            markFailed(claim, "EXTRACTION_FAILED", true, clock.instant());
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", "Extraction failed.", true);
        }
        if (result == null || result.text() == null) {
            markFailed(claim, "EXTRACTION_FAILED", true, clock.instant());
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", "Extraction returned no result.", true);
        }
        return result;
    }

    private void publishStaged(Claim claim, UUID sessionId, ExtractionOutput result,
            List<StagedDerived> staged) {
        PublishOutcome outcome;
        try {
            outcome = transactions.execute(status -> publishInTx(claim, sessionId, result, staged));
        } catch (RuntimeException failure) {
            cleanupStaged(staged);
            markFailed(claim, "EXTRACTION_PUBLISH_FAILED", true, clock.instant());
            throw new QaAttachmentExtractionFailure("EXTRACTION_PUBLISH_FAILED",
                    "Extraction publish failed.", true);
        }
        if (outcome == null || outcome == PublishOutcome.STALE) {
            cleanupStaged(staged);
            throw new QaAttachmentExtractionFailure("STALE_EXTRACTION", "Extraction claim is stale.", true);
        }
        if (outcome == PublishOutcome.EXPIRED) {
            cleanupStaged(staged);
            throw new QaAttachmentExtractionFailure("ATTACHMENT_EXPIRED",
                    "The attachment is no longer available.", false);
        }
    }

    private record AvailableSource(QaAttachmentEntity attachment, QaAttachmentObjectEntity object) { }

    private record AttachmentMedia(List<QaMediaPort.InlineMedia> images,
            List<QaMediaPort.TextSegment> texts, List<QaMediaPort.MissingMedia> missing) {
        static AttachmentMedia expired(UUID attachmentId) {
            return missing(attachmentId, null, "ATTACHMENT_EXPIRED");
        }

        static AttachmentMedia missing(UUID attachmentId, UUID mediaId, String reason) {
            return new AttachmentMedia(List.of(), List.of(),
                    List.of(new QaMediaPort.MissingMedia(attachmentId, null, mediaId, reason)));
        }
    }

    private List<StagedDerived> stageDerivedObjects(Claim claim, QaAttachmentEntity attachment,
            ContentImageExtractor.Result images) {
        List<StagedDerived> staged = new ArrayList<>();
        if (images == null || images.images().isEmpty()) {
            return staged;
        }
        try {
            for (ContentImageExtractor.ExtractedImage image : images.images()) {
                if (image == null || image.content().length == 0
                        || image.mediaType() == null || image.mediaType().isBlank()) {
                    continue;
                }
                UUID objectId = UUID.randomUUID();
                String key = storage.allocateDerivedKey(objectId);
                if (key == null || key.isBlank()) {
                    throw new IllegalStateException("Derived image key allocation failed.");
                }
                String digest = checksum(image.content());
                if (image.checksum() != null && !image.checksum().isBlank()
                        && !image.checksum().equalsIgnoreCase(digest)) {
                    throw new IllegalStateException("Derived image checksum does not match.");
                }
                QaAttachmentObjectEntity row = new QaAttachmentObjectEntity(objectId, key, image.mediaType(),
                        clock.instant());
                row.cleanupPending();
                transactions.executeWithoutResult(status -> {
                    objects.save(row);
                    objects.flush();
                });
                staged.add(new StagedDerived(objectId, key, image, digest));
            }
            noTx.executeWithoutResult(status -> {
                try {
                    for (StagedDerived item : staged) {
                        storage.put(item.objectKey(), item.image().mediaType(), item.image().content());
                    }
                } catch (IOException unavailable) {
                    throw new IllegalStateException("Derived image storage failed.", unavailable);
                }
            });
            return staged;
        } catch (RuntimeException failure) {
            cleanupStaged(staged);
            markFailed(claim, "DERIVED_STORAGE_FAILED", true, clock.instant());
            throw new QaAttachmentExtractionFailure("DERIVED_STORAGE_FAILED",
                    "Derived image storage failed.", true);
        }
    }

    private void cleanupStaged(List<StagedDerived> staged) {
        if (staged == null || staged.isEmpty()) {
            return;
        }
        List<StagedDerived> sorted = staged.stream()
                .sorted(Comparator.comparing(item -> item.objectId()))
                .toList();
        List<UUID> pendingIds = transactions.execute(status -> {
            List<UUID> ids = new ArrayList<>();
            for (StagedDerived item : sorted) {
                QaAttachmentObjectEntity row = objects.findLocked(item.objectId()).orElse(null);
                if (row != null && row.objectState() == QaAttachmentObjectState.CLEANUP_PENDING) {
                    ids.add(row.id());
                }
            }
            return ids;
        });
        if (pendingIds == null || pendingIds.isEmpty()) {
            return;
        }
        Set<UUID> deleted = new HashSet<>();
        noTx.executeWithoutResult(status -> {
            for (StagedDerived item : sorted) {
                if (!pendingIds.contains(item.objectId())) {
                    continue;
                }
                try {
                    storage.delete(item.objectKey());
                    deleted.add(item.objectId());
                } catch (IOException | RuntimeException failure) {
                    LOG.debug("Derived QA object cleanup deferred to orphan sweep ({})",
                            failure.getClass().getSimpleName());
                }
            }
        });
        transactions.executeWithoutResult(status -> {
            for (StagedDerived item : sorted) {
                if (!deleted.contains(item.objectId())) {
                    continue;
                }
                QaAttachmentObjectEntity row = objects.findLocked(item.objectId()).orElse(null);
                if (row != null && row.objectState() == QaAttachmentObjectState.CLEANUP_PENDING) {
                    row.deleted();
                    objects.save(row);
                }
            }
        });
    }

    private ExtractionOutput extract(QaAttachmentEntity attachment, byte[] bytes) {
        String mediaType = attachment.mediaType();
        if (isTextMediaType(mediaType)) {
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            List<ContentTextExtractor.Unit> units = text.isBlank() ? List.of()
                    : List.of(new ContentTextExtractor.Unit("TEXT", "text=1", text));
            return new ExtractionOutput(
                    new ContentTextExtractor.Result("qa-attachment-text", EXTRACTOR_VERSION, units),
                    ContentImageExtractor.Result.empty());
        }
        if (isDirectImage(mediaType)) {
            return new ExtractionOutput(
                    new ContentTextExtractor.Result("qa-attachment-image", EXTRACTOR_VERSION,
                            List.of(new ContentTextExtractor.Unit("FILE_NAME",
                                    "file=" + attachment.filename(), attachment.filename()))),
                    ContentImageExtractor.Result.empty());
        }
        ContentTextExtractor.Result text = extractor.extract(attachment.filename(), mediaType, bytes);
        ContentImageExtractor.Result images = imageExtractor == null
                ? ContentImageExtractor.Result.empty()
                : imageExtractor.extract(attachment.filename(), mediaType, bytes);
        return new ExtractionOutput(text, images == null ? ContentImageExtractor.Result.empty() : images);
    }

    private static boolean isTextMediaType(String mediaType) {
        return "text/plain".equals(mediaType) || "text/markdown".equals(mediaType)
                || "text/csv".equals(mediaType);
    }

    private Claim claimInTx(UUID attachmentId, UUID sessionId, String checksum, Instant now) {
        verifyClaimableAttachment(attachmentId, sessionId, checksum, now);
        QaAttachmentExtractionEntity extraction = extractions.findLocked(attachmentId, checksum,
                EXTRACTOR_VERSION).orElse(null);
        if (extraction == null) {
            return startExtraction(attachmentId, checksum, now);
        }
        if (extraction.ready()) {
            return new Claim(extraction.id(), null, extraction.attempt(), true, attachmentId);
        }
        requireRetryAvailable(extraction, now);
        return reclaimExtraction(extraction, attachmentId, now);
    }

    private void verifyClaimableAttachment(UUID attachmentId, UUID sessionId, String checksum,
            Instant now) {
        QaAttachmentEntity current = attachments.findLocked(attachmentId, sessionId).orElse(null);
        if (current == null || !current.availableAt(now)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        QaAttachmentObjectEntity currentObject = objects.findLocked(current.objectId()).orElse(null);
        if (currentObject == null || currentObject.objectState() != QaAttachmentObjectState.CONFIRMED
                || currentObject.checksum() == null
                || !currentObject.checksum().equalsIgnoreCase(checksum)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
    }

    private Claim startExtraction(UUID attachmentId, String checksum, Instant now) {
        QaAttachmentExtractionEntity extraction = new QaAttachmentExtractionEntity(UUID.randomUUID(),
                attachmentId, checksum, EXTRACTOR_VERSION, now);
        UUID initialEpoch = UUID.randomUUID();
        extraction.claim(now, initialEpoch);
        extraction = extractions.save(extraction);
        return new Claim(extraction.id(), initialEpoch, extraction.attempt(), false, attachmentId);
    }

    private void requireRetryAvailable(QaAttachmentExtractionEntity extraction, Instant now) {
        if (extraction.extractionStatus() == QaAttachmentExtractionState.EXTRACTING
                && extraction.startedAt() != null
                && extraction.startedAt().isAfter(now.minus(CLAIM_TIMEOUT))) {
            throw QaAttachmentFailure.unavailable();
        }
        if (extraction.extractionStatus() == QaAttachmentExtractionState.FAILED) {
            if (!extraction.retryable()) {
                throw new QaAttachmentExtractionFailure(extraction.failureCode(), "Extraction failed.", false);
            }
            if (extraction.attempt() >= MAX_ATTEMPTS) {
                extraction.failed(extraction.failureCode(), false, now);
                extractions.save(extraction);
                throw new QaAttachmentExtractionFailure(extraction.failureCode(),
                        "Extraction retries are exhausted.", false);
            }
        } else if (extraction.extractionStatus() == QaAttachmentExtractionState.EXTRACTING
                && extraction.attempt() >= MAX_ATTEMPTS) {
            extraction.failed("EXTRACTION_STALE", false, now);
            extractions.save(extraction);
            throw new QaAttachmentExtractionFailure("EXTRACTION_STALE",
                    "Extraction retries are exhausted.", false);
        }
    }

    private Claim reclaimExtraction(QaAttachmentExtractionEntity extraction, UUID attachmentId,
            Instant now) {
        UUID epoch = UUID.randomUUID();
        extraction.claim(now, epoch);
        extraction = extractions.save(extraction);
        return new Claim(extraction.id(), epoch, extraction.attempt(), false, attachmentId);
    }

    private PublishOutcome publishInTx(Claim claim, UUID sessionId, ExtractionOutput output,
            List<StagedDerived> staged) {
        QaAttachmentEntity current = attachments.findLocked(claim.attachmentId(), sessionId).orElse(null);
        QaAttachmentObjectEntity originalObject = current == null ? null
                : objects.findLocked(current.objectId()).orElse(null);
        QaAttachmentExtractionEntity extraction = extractions.findLockedById(claim.extractionId()).orElse(null);
        if (!isLiveClaim(extraction, claim)) {
            return PublishOutcome.STALE;
        }
        Instant commitNow = clock.instant();
        String rejection = publishRejection(current, originalObject, extraction, commitNow);
        if (rejection != null) {
            extraction.failed(rejection, false, commitNow);
            extractions.save(extraction);
            return PublishOutcome.EXPIRED;
        }
        List<StagedDerived> orderedStaged = staged.stream()
                .sorted(Comparator.comparing(item -> item.objectId()))
                .toList();
        List<QaAttachmentObjectEntity> derivedRows = lockStagedRows(orderedStaged);
        if (derivedRows == null) {
            return PublishOutcome.STALE;
        }
        for (int i = 0; i < orderedStaged.size(); i++) {
            ContentImageExtractor.ExtractedImage image = orderedStaged.get(i).image();
            QaAttachmentObjectEntity row = derivedRows.get(i);
            row.confirm(image.content().length, orderedStaged.get(i).checksum(), image.mediaType());
            objects.save(row);
        }
        writeManifest(extraction, current, originalObject, output.text(), staged, commitNow);
        return PublishOutcome.READY;
    }

    private static boolean isLiveClaim(QaAttachmentExtractionEntity extraction, Claim claim) {
        return extraction != null
                && extraction.extractionStatus() == QaAttachmentExtractionState.EXTRACTING
                && Objects.equals(extraction.executionEpoch(), claim.epoch())
                && extraction.attempt() == claim.attempt();
    }

    private static String publishRejection(QaAttachmentEntity current,
            QaAttachmentObjectEntity originalObject, QaAttachmentExtractionEntity extraction, Instant now) {
        if (current == null || !current.availableAt(now)) {
            return "ATTACHMENT_EXPIRED";
        }
        if (originalObject == null || originalObject.objectState() != QaAttachmentObjectState.CONFIRMED
                || originalObject.checksum() == null
                || !originalObject.checksum().equalsIgnoreCase(extraction.originalChecksum())) {
            return "ATTACHMENT_CHANGED";
        }
        return null;
    }

    private List<QaAttachmentObjectEntity> lockStagedRows(List<StagedDerived> orderedStaged) {
        List<QaAttachmentObjectEntity> rows = new ArrayList<>();
        for (StagedDerived item : orderedStaged) {
            QaAttachmentObjectEntity row = objects.findLocked(item.objectId()).orElse(null);
            if (row == null || row.objectState() != QaAttachmentObjectState.CLEANUP_PENDING) {
                return null;
            }
            rows.add(row);
        }
        return rows;
    }

    private void writeManifest(QaAttachmentExtractionEntity extraction, QaAttachmentEntity current,
            QaAttachmentObjectEntity originalObject, ContentTextExtractor.Result text,
            List<StagedDerived> staged, Instant commitNow) {
        segments.deleteByExtractionId(extraction.id());
        images.deleteByExtractionId(extraction.id());
        int segmentOrdinal = 0;
        for (ContentTextExtractor.Unit unit : manifestUnits(current, text, staged)) {
            segments.save(new QaAttachmentTextSegmentEntity(UUID.randomUUID(), extraction.id(), segmentOrdinal++,
                    clip(unit.unitType(), 16), clip(unit.unitRef(), 200),
                    unit.text() == null ? "" : unit.text()));
        }
        int imageOrdinal = 0;
        if (isDirectImage(current.mediaType())) {
            images.save(new QaAttachmentImageEntity(UUID.randomUUID(), extraction.id(), imageOrdinal++, "FILE_NAME",
                    clip("file=" + current.filename(), 200), 1, "ORIGINAL", current.mediaType(),
                    originalObject.checksum(), originalObject.id()));
        }
        for (StagedDerived item : staged) {
            images.save(new QaAttachmentImageEntity(UUID.randomUUID(), extraction.id(), imageOrdinal++,
                    clip(item.image().unitType(), 16), clip(item.image().unitRef(), 200),
                    item.image().imageOrdinal(), "DERIVED", item.image().mediaType(),
                    item.checksum(), item.objectId()));
        }
        extraction.ready(commitNow);
        extractions.save(extraction);
    }

    private List<ContentTextExtractor.Unit> manifestUnits(QaAttachmentEntity current,
            ContentTextExtractor.Result text, List<StagedDerived> staged) {
        List<ContentTextExtractor.Unit> units = new ArrayList<>();
        Set<String> locators = new HashSet<>();
        for (ContentTextExtractor.Unit unit : text.units()) {
            if (unit != null) {
                locators.add(unit.unitType() + "|" + unit.unitRef());
                units.add(unit);
            }
        }
        for (StagedDerived item : staged) {
            String unitType = clip(item.image().unitType(), 16);
            String unitRef = clip(item.image().unitRef(), 200);
            if (locators.add(unitType + "|" + unitRef)) {
                units.add(new ContentTextExtractor.Unit(unitType, unitRef,
                        current.filename() + " " + unitRef));
            }
        }
        return units;
    }

    private void markFailed(Claim claim, String code, boolean retryable, Instant now) {
        transactions.executeWithoutResult(status -> {
            QaAttachmentExtractionEntity extraction = extractions.findLockedById(claim.extractionId()).orElse(null);
            if (extraction == null || extraction.extractionStatus() != QaAttachmentExtractionState.EXTRACTING
                    || !Objects.equals(extraction.executionEpoch(), claim.epoch())
                    || extraction.attempt() != claim.attempt()) {
                return;
            }
            extraction.failed(code, retryable, now);
            extractions.save(extraction);
        });
    }

    private void markAttachmentMissing(UUID attachmentId, UUID sessionId, UUID objectId, Instant now) {
        transactions.executeWithoutResult(status -> {
            QaAttachmentEntity current = attachments.findLocked(attachmentId, sessionId).orElse(null);
            if (current != null) {
                current.markObjectMissing(now);
                attachments.save(current);
            }
            QaAttachmentObjectEntity currentObject = objects.findLocked(objectId).orElse(null);
            if (currentObject != null && currentObject.objectState() == QaAttachmentObjectState.CONFIRMED) {
                currentObject.deleted();
                objects.save(currentObject);
            }
        });
    }

    private Extracted loadReady(UUID extractionId) {
        QaAttachmentExtractionEntity extraction = extractions.findById(extractionId)
                .orElseThrow(() -> new QaAttachmentExtractionFailure("EXTRACTION_MISSING",
                        "Extraction result is missing.", true));
        if (!extraction.ready()) {
            throw new QaAttachmentExtractionFailure("EXTRACTION_NOT_READY", "Extraction is not ready.", true);
        }
        return new Extracted(segments.findByExtractionIdOrderByOrdinalAsc(extractionId),
                images.findByExtractionIdOrderByOrdinalAsc(extractionId));
    }

    private static String clip(String value, int max) {
        String safe = value == null || value.isBlank() ? "TEXT" : value;
        return safe.length() <= max ? safe : safe.substring(0, max);
    }

    private static boolean isDirectImage(String mediaType) {
        return mediaType != null && mediaType.startsWith("image/");
    }

    private static String checksum(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    private enum PublishOutcome {
        READY,
        STALE,
        EXPIRED
    }

    private record Claim(UUID extractionId, UUID epoch, int attempt, boolean ready, UUID attachmentId) { }

    private record ExtractionOutput(ContentTextExtractor.Result text, ContentImageExtractor.Result images) { }

    private record StagedDerived(UUID objectId, String objectKey, ContentImageExtractor.ExtractedImage image,
            String checksum) { }

    private record Extracted(List<QaAttachmentTextSegmentEntity> segments,
            List<QaAttachmentImageEntity> images) { }
}
