package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
    static final String EXTRACTOR_VERSION = "1";
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration CLAIM_TIMEOUT = Duration.ofSeconds(120);

    private final QaAttachmentRepository attachments;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentExtractionRepository extractions;
    private final QaAttachmentTextSegmentRepository segments;
    private final QaAttachmentImageRepository images;
    private final QaAttachmentStorage storage;
    private final ContentTextExtractor extractor;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public QaAttachmentExtractionService(QaAttachmentRepository attachments,
            QaAttachmentObjectRepository objects, QaAttachmentExtractionRepository extractions,
            QaAttachmentTextSegmentRepository segments, QaAttachmentImageRepository images,
            QaAttachmentStorage storage, ContentTextExtractor extractor,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.attachments = attachments;
        this.objects = objects;
        this.extractions = extractions;
        this.segments = segments;
        this.images = images;
        this.storage = storage;
        this.extractor = extractor;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /** Resolves the ordered attachments for one model request, extracting on demand if needed. */
    public QaMediaPort.PreparedMedia prepareMedia(UUID actorId, UUID sessionId,
            List<QaPorts.AttachmentRef> refs, QaMediaPort.MediaBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (refs == null || refs.isEmpty()) {
            return QaMediaPort.PreparedMedia.empty();
        }
        Instant now = clock.instant();
        List<QaMediaPort.InlineMedia> outputImages = new ArrayList<>();
        List<QaMediaPort.TextSegment> outputTexts = new ArrayList<>();
        List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
        long totalImageBytes = 0;
        for (QaPorts.AttachmentRef ref : refs) {
            if (ref == null) {
                continue;
            }
            if (ref.expiresAt() != null && !ref.expiresAt().isAfter(now)) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null, "ATTACHMENT_EXPIRED"));
                continue;
            }
            QaAttachmentEntity attachment = attachments.findByIdAndSessionId(ref.attachmentId(), sessionId)
                    .orElse(null);
            if (attachment == null || !attachment.availableAt(now)) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null, "ATTACHMENT_EXPIRED"));
                continue;
            }
            QaAttachmentObjectEntity object = objects.findById(attachment.objectId()).orElse(null);
            if (object == null || object.objectState() != QaAttachmentObjectState.CONFIRMED
                    || object.checksum() == null) {
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null, "ATTACHMENT_EXPIRED"));
                continue;
            }
            Extracted extracted;
            try {
                extracted = ensureReady(actorId, sessionId, attachment, object, now);
            } catch (QaAttachmentExtractionFailure failure) {
                if (failure.retryable()) {
                    throw QaAttachmentFailure.unavailable();
                }
                missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, null,
                        "ATTACHMENT_EXTRACTION_FAILED"));
                continue;
            }
            for (var segment : extracted.segments()) {
                outputTexts.add(new QaMediaPort.TextSegment(attachment.id(), attachment.filename(), segment.text()));
            }
            for (var image : extracted.images()) {
                QaAttachmentObjectEntity imageObject = objects.findById(image.objectId()).orElse(null);
                if (imageObject == null || imageObject.objectState() != QaAttachmentObjectState.CONFIRMED
                        || imageObject.sizeBytes() == null) {
                    missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, image.id(),
                            "MEDIA_IMAGE_MISSING"));
                    continue;
                }
                long size = imageObject.sizeBytes();
                if (size > budget.maxItemBytes()) {
                    missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, image.id(),
                            "MEDIA_ITEM_TOO_LARGE"));
                    continue;
                }
                if (outputImages.size() >= budget.maxItems() || totalImageBytes + size > budget.maxTotalBytes()) {
                    missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, image.id(),
                            "MEDIA_BUDGET_EXCEEDED"));
                    continue;
                }
                Optional<byte[]> content;
                try {
                    content = storage.read(imageObject.immutableKey(), size);
                } catch (IOException unavailable) {
                    throw QaAttachmentFailure.storageUnavailable();
                }
                if (content.isEmpty() || content.get().length == 0
                        || !checksum(content.get()).equalsIgnoreCase(image.checksum())) {
                    missing.add(new QaMediaPort.MissingMedia(ref.attachmentId(), null, image.id(),
                            "MEDIA_IMAGE_MISSING"));
                    continue;
                }
                outputImages.add(new QaMediaPort.InlineMedia(image.id(), attachment.id(), null, null, null,
                        image.mediaType(), image.unitRef(), content.get()));
                totalImageBytes += size;
            }
        }
        return new QaMediaPort.PreparedMedia(outputImages, outputTexts, missing);
    }

    private Extracted ensureReady(UUID actorId, UUID sessionId, QaAttachmentEntity attachment,
            QaAttachmentObjectEntity object, Instant now) {
        QaAttachmentExtractionEntity existing = extractions
                .findByAttachmentIdAndOriginalChecksumAndExtractorVersion(attachment.id(), object.checksum(),
                        EXTRACTOR_VERSION)
                .orElse(null);
        if (existing != null) {
            if (existing.ready()) {
                return loadReady(existing.id());
            }
            if (existing.extractionStatus() == QaAttachmentExtractionState.FAILED && !existing.retryable()) {
                throw new QaAttachmentExtractionFailure(existing.failureCode(), "Extraction failed.", false);
            }
        }
        Claim claim = transactions.execute(status -> claimInTx(attachment, object, now));
        if (claim == null) {
            throw new QaAttachmentExtractionFailure("EXTRACTION_CLAIM", "Extraction could not be claimed.", true);
        }
        if (claim.ready()) {
            return loadReady(claim.extractionId());
        }
        byte[] bytes;
        try {
            Optional<byte[]> stored = storage.read(object.immutableKey(), attachment.sizeBytes());
            if (stored.isEmpty()) {
                markAttachmentMissing(attachment, object, now);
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
        ContentTextExtractor.Result result;
        try {
            result = extract(attachment, bytes);
        } catch (ContentExtractionException failure) {
            markFailed(claim, "EXTRACTION_FAILED", failure.retryable(), now);
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", failure.getMessage(), failure.retryable());
        } catch (RuntimeException failure) {
            markFailed(claim, "EXTRACTION_FAILED", true, now);
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", "Extraction failed.", true);
        }
        if (result == null) {
            markFailed(claim, "EXTRACTION_FAILED", true, now);
            throw new QaAttachmentExtractionFailure("EXTRACTION_FAILED", "Extraction returned no result.", true);
        }
        PublishOutcome outcome = transactions.execute(status -> publishInTx(claim, attachment, object, result, now));
        if (outcome == PublishOutcome.STALE) {
            throw new QaAttachmentExtractionFailure("STALE_EXTRACTION", "Extraction claim is stale.", true);
        }
        if (outcome == PublishOutcome.EXPIRED) {
            throw new QaAttachmentExtractionFailure("ATTACHMENT_EXPIRED", "The attachment is no longer available.",
                    false);
        }
        return loadReady(claim.extractionId());
    }

    private ContentTextExtractor.Result extract(QaAttachmentEntity attachment, byte[] bytes) {
        String mediaType = attachment.mediaType();
        if (isTextMediaType(mediaType)) {
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            List<ContentTextExtractor.Unit> units = text.isBlank() ? List.of()
                    : List.of(new ContentTextExtractor.Unit("TEXT", "text=1", text));
            return new ContentTextExtractor.Result("qa-attachment-text", EXTRACTOR_VERSION, units);
        }
        if (isDirectImage(mediaType)) {
            return new ContentTextExtractor.Result("qa-attachment-image", EXTRACTOR_VERSION,
                    List.of(new ContentTextExtractor.Unit("FILE_NAME", "file=" + attachment.filename(),
                            attachment.filename())));
        }
        return extractor.extract(attachment.filename(), mediaType, bytes);
    }

    private static boolean isTextMediaType(String mediaType) {
        return "text/plain".equals(mediaType) || "text/markdown".equals(mediaType)
                || "text/csv".equals(mediaType);
    }

    private Claim claimInTx(QaAttachmentEntity attachment, QaAttachmentObjectEntity object, Instant now) {
        QaAttachmentEntity current = attachments.findLocked(attachment.id(), attachment.sessionId()).orElse(null);
        if (current == null || !current.availableAt(now)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        QaAttachmentObjectEntity currentObject = objects.findLocked(attachment.objectId()).orElse(null);
        if (currentObject == null || currentObject.objectState() != QaAttachmentObjectState.CONFIRMED
                || currentObject.checksum() == null
                || !currentObject.checksum().equalsIgnoreCase(object.checksum())) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        QaAttachmentExtractionEntity extraction = extractions.findLocked(attachment.id(), object.checksum(),
                EXTRACTOR_VERSION).orElse(null);
        if (extraction == null) {
            extraction = new QaAttachmentExtractionEntity(UUID.randomUUID(), attachment.id(), object.checksum(),
                    EXTRACTOR_VERSION, now);
            UUID initialEpoch = UUID.randomUUID();
            extraction.claim(now, initialEpoch);
            extraction = extractions.save(extraction);
            return new Claim(extraction.id(), initialEpoch, extraction.attempt(), false);
        }
        if (extraction.ready()) {
            return new Claim(extraction.id(), null, extraction.attempt(), true);
        }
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
                throw new QaAttachmentExtractionFailure(extraction.failureCode(),
                        "Extraction retries are exhausted.", true);
            }
        }
        UUID epoch = UUID.randomUUID();
        extraction.claim(now, epoch);
        extraction = extractions.save(extraction);
        return new Claim(extraction.id(), epoch, extraction.attempt(), false);
    }

    private PublishOutcome publishInTx(Claim claim, QaAttachmentEntity attachment,
            QaAttachmentObjectEntity object, ContentTextExtractor.Result result, Instant now) {
        QaAttachmentEntity current = attachments.findLocked(attachment.id(), attachment.sessionId()).orElse(null);
        QaAttachmentExtractionEntity extraction = extractions.findLockedById(claim.extractionId()).orElse(null);
        if (extraction == null || extraction.extractionStatus() != QaAttachmentExtractionState.EXTRACTING
                || !Objects.equals(extraction.executionEpoch(), claim.epoch())
                || extraction.attempt() != claim.attempt()) {
            return PublishOutcome.STALE;
        }
        if (current == null || !current.availableAt(now)) {
            extraction.failed("ATTACHMENT_EXPIRED", false, now);
            extractions.save(extraction);
            return PublishOutcome.EXPIRED;
        }
        QaAttachmentObjectEntity currentObject = objects.findLocked(current.objectId()).orElse(null);
        if (currentObject == null || currentObject.objectState() != QaAttachmentObjectState.CONFIRMED
                || currentObject.checksum() == null
                || !currentObject.checksum().equalsIgnoreCase(extraction.originalChecksum())) {
            extraction.failed("ATTACHMENT_CHANGED", false, now);
            extractions.save(extraction);
            return PublishOutcome.EXPIRED;
        }
        segments.deleteByExtractionId(extraction.id());
        images.deleteByExtractionId(extraction.id());
        int ordinal = 0;
        for (ContentTextExtractor.Unit unit : result.units()) {
            segments.save(new QaAttachmentTextSegmentEntity(UUID.randomUUID(), extraction.id(), ordinal++,
                    unit.unitType(), unit.unitRef(), unit.text() == null ? "" : unit.text()));
        }
        if (isDirectImage(attachment.mediaType())) {
            images.save(new QaAttachmentImageEntity(UUID.randomUUID(), extraction.id(), 0, "FILE_NAME",
                    "file=" + attachment.filename(), 1, "ORIGINAL", attachment.mediaType(),
                    currentObject.checksum(), currentObject.id()));
        }
        extraction.ready(now);
        extractions.save(extraction);
        return PublishOutcome.READY;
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

    private void markAttachmentMissing(QaAttachmentEntity attachment, QaAttachmentObjectEntity object, Instant now) {
        transactions.executeWithoutResult(status -> {
            QaAttachmentEntity current = attachments.findLocked(attachment.id(), attachment.sessionId()).orElse(null);
            if (current != null) {
                current.markObjectMissing(now);
                attachments.save(current);
            }
            QaAttachmentObjectEntity currentObject = objects.findLocked(object.id()).orElse(null);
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

    private record Claim(UUID extractionId, UUID epoch, int attempt, boolean ready) { }

    private record Extracted(List<QaAttachmentTextSegmentEntity> segments,
            List<QaAttachmentImageEntity> images) { }
}
