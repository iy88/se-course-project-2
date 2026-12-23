package io.github.iy88.project2.qa.attachment;

import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Observes OSS metadata outside business transactions and retains the earliest known cutoff. */
@Service
public class QaAttachmentLifecycle {
    private final QaAttachmentRepository attachments;
    private final QaAttachmentStorage storage;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentTasks tasks;
    private final TransactionTemplate transactions;

    public QaAttachmentLifecycle(QaAttachmentRepository attachments, QaAttachmentStorage storage,
            QaAttachmentTasks tasks, PlatformTransactionManager transactionManager,
            QaAttachmentObjectRepository objects) {
        this.attachments = attachments;
        this.storage = storage;
        this.objects = objects;
        this.tasks = tasks;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Optional<QaAttachmentStorage.ObjectMeta> probe(QaAttachmentObjectEntity object) {
        try {
            return storage.probe(object.immutableKey());
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    /** Commit a verified loss independently of a rejected generation or open request. */
    public void confirmMissing(QaAttachmentEntity observed, QaAttachmentObjectEntity expected, Instant now) {
        transactions.executeWithoutResult(status -> {
            var current = attachments.findLocked(observed.id(), observed.sessionId())
                    .filter(row -> Objects.equals(observed.objectId(), row.objectId()))
                    .orElseThrow(QaAttachmentFailure::storageUnavailable);
            if (current.objectMissingAt() != null) {
                return;
            }
            if (!current.availableAt(now)) {
                throw QaAttachmentFailure.attachmentExpired();
            }
            var object = objects.findLocked(current.objectId()).orElse(null);
            if (!sameObject(expected, object)) {
                throw QaAttachmentFailure.storageUnavailable();
            }
            current.markObjectMissing(now);
            if (object != null && object.objectState() == QaAttachmentObjectState.CONFIRMED) {
                object.deleted();
                objects.save(object);
            }
            tasks.cleanupAttachment(current.id(), now);
        });
    }

    private static boolean sameObject(QaAttachmentObjectEntity expected, QaAttachmentObjectEntity current) {
        if (expected == null || current == null) {
            return current == expected;
        }
        return current.id().equals(expected.id())
                && current.objectState() == expected.objectState()
                && Objects.equals(current.immutableKey(), expected.immutableKey())
                && Objects.equals(current.checksum(), expected.checksum());
    }

    public Instant synchronizeExpiry(QaAttachmentEntity observed, Instant reportedExpiry) {
        if (reportedExpiry == null
                || (observed.expiresAt() != null && !reportedExpiry.isBefore(observed.expiresAt()))) {
            return observed.expiresAt();
        }
        return synchronizeLocked(observed, reportedExpiry).expiresAt();
    }

    QaAttachmentEntity synchronizeLocked(QaAttachmentEntity observed, Instant reportedExpiry) {
        if (reportedExpiry != null && !reportedExpiry.isAfter(observed.storedAt())) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        // Keep the observed cutoff even when a subsequent admission transaction rejects the operation.
        return transactions.execute(status -> {
            QaAttachmentEntity current = attachments.findLocked(observed.id(), observed.sessionId())
                    .filter(row -> observed.objectId().equals(row.objectId()))
                    .orElseThrow(QaAttachmentFailure::attachmentExpired);
            if (current.recordEarlierExpiry(reportedExpiry)) {
                tasks.cleanupAttachment(current.id(), reportedExpiry);
            }
            return current;
        });
    }
}
