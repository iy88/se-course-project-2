package io.github.iy88.project2.qa.attachment;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Expiry cleanup for temporary QA attachments. Business transactions only move objects to
 * CLEANUP_PENDING; provider calls run outside a transaction and deletion is idempotent.
 */
@Service
public class QaAttachmentCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(QaAttachmentCleanup.class);
    static final Duration UPLOAD_CLEANUP_GRACE = Duration.ofMinutes(15);

    private final QaAttachmentUploadRepository uploads;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentRepository attachments;
    private final QaAttachmentExtractionRepository extractions;
    private final QaAttachmentTextSegmentRepository segments;
    private final QaAttachmentImageRepository images;
    private final QaAttachmentStorage storage;
    private final TransactionTemplate transactions;

    public QaAttachmentCleanup(QaAttachmentUploadRepository uploads, QaAttachmentObjectRepository objects,
            QaAttachmentRepository attachments, QaAttachmentExtractionRepository extractions,
            QaAttachmentTextSegmentRepository segments, QaAttachmentImageRepository images,
            QaAttachmentStorage storage, PlatformTransactionManager transactionManager) {
        this.uploads = uploads;
        this.objects = objects;
        this.attachments = attachments;
        this.extractions = extractions;
        this.segments = segments;
        this.images = images;
        this.storage = storage;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public int cleanupExpiredUploads(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("The cleanup limit must be positive.");
        }
        Instant cutoff = now.minus(UPLOAD_CLEANUP_GRACE);
        int cleaned = 0;
        for (QaAttachmentUploadEntity candidate : uploads.findUnconfirmedExpired(cutoff,
                QaAttachmentObjectState.DELETED, PageRequest.of(0, limit))) {
            if (cleanupUpload(candidate.id(), candidate.sessionId(), cutoff) == Outcome.DONE) {
                cleaned++;
            }
        }
        return cleaned;
    }

    public int cleanupExpiredAttachments(Instant now, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("The cleanup limit must be positive.");
        }
        int cleaned = 0;
        for (QaAttachmentEntity candidate : attachments.findExpired(now, PageRequest.of(0, limit))) {
            if (cleanupAttachment(candidate.id(), candidate.sessionId(), now) == Outcome.DONE) {
                cleaned++;
            }
        }
        return cleaned;
    }

    /** Processes one outbox cleanup intent; retryable storage failures propagate to the worker. */
    public void processUploadCleanup(UUID uploadId, Instant now) {
        QaAttachmentUploadEntity upload = uploads.findById(uploadId).orElse(null);
        if (upload == null) {
            return;
        }
        if (cleanupUpload(uploadId, upload.sessionId(), now.minus(UPLOAD_CLEANUP_GRACE)) == Outcome.RETRY) {
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    /** Processes one outbox cleanup intent; retryable storage failures propagate to the worker. */
    public void processAttachmentCleanup(UUID attachmentId, Instant now) {
        QaAttachmentEntity attachment = attachments.findById(attachmentId).orElse(null);
        if (attachment == null) {
            return;
        }
        if (cleanupAttachment(attachmentId, attachment.sessionId(), now) == Outcome.RETRY) {
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    private Outcome cleanupUpload(UUID uploadId, UUID sessionId, Instant cutoff) {
        PendingDelete pending = transactions.execute(status -> prepareUploadDelete(uploadId, sessionId, cutoff));
        if (pending == null) {
            return Outcome.SKIPPED;
        }
        if (!deleteAll(pending.objects())) {
            return Outcome.RETRY;
        }
        transactions.executeWithoutResult(status -> finishObjectDelete(pending.objects()));
        return Outcome.DONE;
    }

    private PendingDelete prepareUploadDelete(UUID uploadId, UUID sessionId, Instant cutoff) {
        QaAttachmentUploadEntity upload = uploads.findLockedById(uploadId).orElse(null);
        if (upload == null || !upload.sessionId().equals(sessionId)
                || upload.confirmedAttachmentId() != null || upload.latestSignatureExpiry().isAfter(cutoff)) {
            return null;
        }
        QaAttachmentObjectEntity object = objects.findLocked(upload.objectId()).orElse(null);
        if (object == null || object.objectState() == QaAttachmentObjectState.CONFIRMED
                || object.objectState() == QaAttachmentObjectState.DELETED) {
            return null;
        }
        if (object.issued()) {
            object.cleanupPending();
            objects.save(object);
        }
        return new PendingDelete(List.of(new PendingObject(object.id(), object.immutableKey())));
    }

    private Outcome cleanupAttachment(UUID attachmentId, UUID sessionId, Instant now) {
        PendingDelete pending = transactions.execute(status -> prepareAttachmentDelete(attachmentId, sessionId, now));
        if (pending == null) {
            return Outcome.SKIPPED;
        }
        if (!deleteAll(pending.objects())) {
            return Outcome.RETRY;
        }
        transactions.executeWithoutResult(status -> finishAttachmentDelete(attachmentId, sessionId, now,
                pending.objects()));
        return Outcome.DONE;
    }

    private PendingDelete prepareAttachmentDelete(UUID attachmentId, UUID sessionId, Instant now) {
        QaAttachmentEntity attachment = attachments.findLocked(attachmentId, sessionId).orElse(null);
        if (attachment == null || attachment.objectMissingAt() != null
                || attachment.expiresAt() == null || attachment.expiresAt().isAfter(now)) {
            return null;
        }
        Map<UUID, PendingObject> pending = new LinkedHashMap<>();
        QaAttachmentObjectEntity original = objects.findLocked(attachment.objectId()).orElse(null);
        if (original != null && original.objectState() == QaAttachmentObjectState.ISSUED) {
            return null;
        }
        addPendingObject(pending, original);
        for (QaAttachmentExtractionEntity extraction : extractions.findByAttachmentId(attachmentId)) {
            for (QaAttachmentImageEntity image : images.findByExtractionIdOrderByOrdinalAsc(extraction.id())) {
                if (image.objectId().equals(attachment.objectId())) {
                    continue;
                }
                addPendingObject(pending, objects.findLocked(image.objectId()).orElse(null));
            }
        }
        return new PendingDelete(List.copyOf(pending.values()));
    }

    private void addPendingObject(Map<UUID, PendingObject> pending, QaAttachmentObjectEntity object) {
        if (object == null || object.objectState() == QaAttachmentObjectState.DELETED) {
            return;
        }
        if (object.objectState() == QaAttachmentObjectState.CONFIRMED) {
            object.cleanupPending();
            objects.save(object);
            pending.put(object.id(), new PendingObject(object.id(), object.immutableKey()));
        } else if (object.objectState() == QaAttachmentObjectState.CLEANUP_PENDING) {
            pending.put(object.id(), new PendingObject(object.id(), object.immutableKey()));
        }
    }

    private boolean deleteAll(List<PendingObject> pending) {
        for (PendingObject object : pending) {
            try {
                storage.delete(object.objectKey());
            } catch (IOException failure) {
                LOG.warn("QA attachment cleanup will retry ({})", failure.getClass().getSimpleName());
                return false;
            }
        }
        return true;
    }

    private void finishObjectDelete(List<PendingObject> pending) {
        for (PendingObject item : pending) {
            QaAttachmentObjectEntity object = objects.findLocked(item.objectId()).orElse(null);
            if (object != null && object.objectState() == QaAttachmentObjectState.CLEANUP_PENDING) {
                object.deleted();
                objects.save(object);
            }
        }
    }

    private void finishAttachmentDelete(UUID attachmentId, UUID sessionId, Instant now,
            List<PendingObject> pending) {
        QaAttachmentEntity attachment = attachments.findLocked(attachmentId, sessionId).orElse(null);
        if (attachment != null) {
            attachment.markObjectMissing(now);
            attachments.save(attachment);
        }
        for (PendingObject item : pending) {
            QaAttachmentObjectEntity object = objects.findLocked(item.objectId()).orElse(null);
            if (object != null && object.objectState() != QaAttachmentObjectState.ISSUED) {
                object.deleted();
                objects.save(object);
            }
        }
        for (QaAttachmentExtractionEntity extraction : extractions.findByAttachmentId(attachmentId)) {
            segments.deleteByExtractionId(extraction.id());
            images.deleteByExtractionId(extraction.id());
            extractions.delete(extraction);
        }
    }

    private record PendingObject(UUID objectId, String objectKey) { }

    private record PendingDelete(List<PendingObject> objects) { }

    private enum Outcome {
        SKIPPED,
        DONE,
        RETRY
    }
}
