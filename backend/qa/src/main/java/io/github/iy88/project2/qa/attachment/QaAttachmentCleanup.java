package io.github.iy88.project2.qa.attachment;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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
    static final Duration DERIVED_CLEANUP_DELAY = Duration.ofMinutes(15);
    static final Duration UNCERTAIN_PUT_RECHECK = Duration.ofMinutes(15);

    private final QaAttachmentUploadRepository uploads;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentRepository attachments;
    private final QaAttachmentExtractionRepository extractions;
    private final QaAttachmentTextSegmentRepository segments;
    private final QaAttachmentImageRepository images;
    private final QaAttachmentStorage storage;
    private final TransactionTemplate transactions;
    private final TransactionTemplate noTx;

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
        this.noTx = new TransactionTemplate(transactionManager);
        this.noTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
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
        if (attachment == null) {
            return null;
        }
        boolean due = attachment.revoked() || attachment.objectMissingAt() != null
                || (attachment.expiresAt() != null && !attachment.expiresAt().isAfter(now));
        if (!due) {
            return null;
        }
        // Only explicit revocation deletes a live original. OSS owns natural expiry.
        if (!attachment.revoked() && attachment.objectMissingAt() == null) {
            return new PendingDelete(List.of());
        }
        TreeSet<UUID> objectIds = new TreeSet<>();
        if (attachment.revoked() && attachment.objectId() != null) {
            objectIds.add(attachment.objectId());
        }
        for (QaAttachmentExtractionEntity extraction : extractions.findByAttachmentId(attachmentId)) {
            for (QaAttachmentImageEntity image : images.findByExtractionIdOrderByOrdinalAsc(extraction.id())) {
                if (image.objectId() != null && !image.objectId().equals(attachment.objectId())) {
                    objectIds.add(image.objectId());
                }
            }
        }
        Map<UUID, PendingObject> pending = new LinkedHashMap<>();
        for (UUID objectId : objectIds) {
            addPendingObject(pending, objects.findLocked(objectId).orElse(null));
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
        return Boolean.TRUE.equals(noTx.execute(status -> deleteOutsideTransaction(pending)));
    }

    private boolean deleteOutsideTransaction(List<PendingObject> pending) {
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

    /** Cleans one unreferenced staged/orphan object outside the business transaction. */
    public void processObjectCleanup(UUID objectId, Instant now) {
        cleanupObject(objectId, now, false);
    }

    void discardStagedObject(UUID objectId, Instant now) {
        cleanupObject(objectId, now, true);
    }

    private void cleanupObject(UUID objectId, Instant now, boolean discard) {
        ClaimedObject pending = transactions.execute(status -> prepareObjectDelete(objectId, now, discard));
        if (pending == null) {
            return;
        }
        if (!deleteAll(List.of(new PendingObject(objectId, pending.objectKey())))) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        transactions.executeWithoutResult(status -> finishClaimedDelete(objectId, pending, now));
    }

    private ClaimedObject prepareObjectDelete(UUID objectId, Instant now, boolean discard) {
        QaAttachmentObjectEntity object = objects.findLocked(objectId).orElse(null);
        if (object == null || !eligibleForObjectCleanup(object, now, discard)) {
            return null;
        }
        if (!discard && object.objectState() == QaAttachmentObjectState.STAGED
                && extractions.executionLive(object.derivedExecutionEpoch(),
                        now.minus(QaAttachmentExtractionService.CLAIM_TIMEOUT))) {
            return null;
        }
        if (attachments.existsByObjectId(objectId) || uploads.existsByObjectId(objectId)
                || images.existsByObjectId(objectId)) {
            return null;
        }
        object.claimCleanup();
        objects.save(object);
        return new ClaimedObject(object.immutableKey(), object.derivedPutPending());
    }

    private static boolean eligibleForObjectCleanup(QaAttachmentObjectEntity object, Instant now, boolean discard) {
        return switch (object.objectState()) {
            case CONFIRMED -> false;
            case DELETED -> object.derivedPutPending() && !discard
                    && (object.deleteRetryAt() == null || !object.deleteRetryAt().isAfter(now));
            case STAGED -> discard || !object.createdAt().isAfter(now.minus(DERIVED_CLEANUP_DELAY));
            case ISSUED -> !object.createdAt().isAfter(now.minus(UPLOAD_CLEANUP_GRACE));
            case CLEANUP_PENDING, CLEANUP_CLAIMED -> true;
        };
    }

    private void finishClaimedDelete(UUID objectId, ClaimedObject pending, Instant now) {
        QaAttachmentObjectEntity object = objects.findLocked(objectId).orElse(null);
        if (object == null || object.objectState() != QaAttachmentObjectState.CLEANUP_CLAIMED
                || object.derivedPutPending() != pending.derivedPutPending()) {
            return;
        }
        object.deleted();
        if (pending.derivedPutPending()) {
            // A timed-out or interrupted PUT may still reach the provider after this DELETE.
            object.retryDeleteAt(now.plus(UNCERTAIN_PUT_RECHECK));
        }
        objects.save(object);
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
        if (attachment != null && attachment.revoked() && !pending.isEmpty()) {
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
        purgeExtraction(attachmentId);
    }

    private void purgeExtraction(UUID attachmentId) {
        for (QaAttachmentExtractionEntity extraction : extractions.findByAttachmentId(attachmentId)) {
            segments.deleteByExtractionId(extraction.id());
            images.deleteByExtractionId(extraction.id());
            extractions.delete(extraction);
        }
    }

    private record PendingObject(UUID objectId, String objectKey) { }

    private record PendingDelete(List<PendingObject> objects) { }

    private record ClaimedObject(String objectKey, boolean derivedPutPending) { }

    private enum Outcome {
        SKIPPED,
        DONE,
        RETRY
    }
}
