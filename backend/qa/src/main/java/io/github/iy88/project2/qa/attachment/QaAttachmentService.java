package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issues, confirms, opens and expires temporary QA attachments. Provider calls (storage reads and
 * signing) stay outside database transactions; state changes revalidate the ticket, object, expiry
 * and session under row locks.
 */
@Service
public class QaAttachmentService {
    static final long DEFAULT_UPLOAD_URL_TTL_SECONDS = 900;
    static final long DEFAULT_READ_URL_TTL_SECONDS = 300;
    private static final int FILE_NAME_MAX_CHARS = 255;

    private static final Set<String> SUPPORTED_MEDIA_TYPES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "image/png",
            "image/jpeg",
            "text/plain",
            "text/markdown",
            "text/csv");

    private final QaAttachmentUploadRepository uploads;
    private final QaAttachmentObjectRepository objects;
    private final QaAttachmentRepository attachments;
    private final QaAttachmentStorage storage;
    private final QaAttachmentTasks tasks;
    private final ObjectProvider<QaPorts.QaReadPort> readPorts;
    private final QaAttachmentSessionGuard sessionGuard;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final long uploadWindowSeconds;
    private final long maxBytes;
    private final long uploadUrlTtlSeconds;
    private final long readUrlTtlSeconds;
    private final QaAttachmentLimits limits;
    private final QaAttachmentContentValidator validator;

    @Autowired
    public QaAttachmentService(QaAttachmentUploadRepository uploads, QaAttachmentObjectRepository objects,
            QaAttachmentRepository attachments, QaAttachmentStorage storage, QaAttachmentTasks tasks,
            ObjectProvider<QaPorts.QaReadPort> readPorts, PlatformTransactionManager transactionManager,
            Clock clock, @Value("${QA_ATTACHMENT_UPLOAD_WINDOW_SECONDS:86400}") long uploadWindowSeconds,
            @Value("${QA_ATTACHMENT_MAX_BYTES:10485760}") long maxBytes,
            @Value("${QA_ATTACHMENT_UPLOAD_URL_TTL_SECONDS:900}") long uploadUrlTtlSeconds,
            @Value("${QA_ATTACHMENT_READ_URL_TTL_SECONDS:300}") long readUrlTtlSeconds,
            QaAttachmentSessionGuard sessionGuard,
            ObjectProvider<QaAttachmentPdfInspector> pdfInspectors) {
        this(uploads, objects, attachments, storage, tasks, readPorts, transactionManager, clock, uploadWindowSeconds,
                maxBytes, uploadUrlTtlSeconds, readUrlTtlSeconds,
                sessionGuard,
                pdfInspectors == null ? null : pdfInspectors.getIfAvailable(), QaAttachmentLimits.defaults());
    }

    QaAttachmentService(QaAttachmentUploadRepository uploads, QaAttachmentObjectRepository objects,
            QaAttachmentRepository attachments, QaAttachmentStorage storage, QaAttachmentTasks tasks,
            ObjectProvider<QaPorts.QaReadPort> readPorts, PlatformTransactionManager transactionManager,
            Clock clock, long uploadWindowSeconds, long maxBytes, long uploadUrlTtlSeconds, long readUrlTtlSeconds,
            QaAttachmentSessionGuard sessionGuard, QaAttachmentPdfInspector pdfInspector,
            QaAttachmentLimits limits) {
        if (uploadWindowSeconds < 1 || maxBytes < 1 || uploadUrlTtlSeconds < 1 || readUrlTtlSeconds < 1) {
            throw new IllegalArgumentException("QA attachment limits must be positive.");
        }
        this.uploads = uploads;
        this.objects = objects;
        this.attachments = attachments;
        this.storage = storage;
        this.tasks = tasks;
        this.readPorts = readPorts;
        this.sessionGuard = Objects.requireNonNull(sessionGuard, "sessionGuard");
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.uploadWindowSeconds = uploadWindowSeconds;
        this.maxBytes = maxBytes;
        this.uploadUrlTtlSeconds = uploadUrlTtlSeconds;
        this.readUrlTtlSeconds = readUrlTtlSeconds;
        this.limits = Objects.requireNonNull(limits, "limits");
        this.validator = new QaAttachmentContentValidator(pdfInspector);
    }

    public record FileSpec(String mediaType, long sizeBytes, String checksumAlgorithm, String checksum) { }

    public record BeginUpload(UUID requestId, String filename, FileSpec fileSpec) { }

    public record UploadTicket(UUID uploadId, String putUrl, Map<String, String> requiredHeaders,
            Instant uploadExpiresAt) { }

    private record ValidatedStoredObject(long sizeBytes, String checksum, Instant storedAt,
            Instant expiresAt) { }

    public UploadTicket beginUpload(UUID actorId, UUID sessionId, BeginUpload request) {
        Validated validated = validate(request);
        String specHash = specHash(validated);
        try {
            return require(transactions.execute(status -> beginInTx(actorId, sessionId, validated, specHash)));
        } catch (DataIntegrityViolationException race) {
            try {
                return require(transactions.execute(status -> beginInTx(actorId, sessionId, validated, specHash)));
            } catch (DataIntegrityViolationException conflict) {
                throw QaAttachmentFailure.unavailable();
            }
        }
    }

    public QaViews.AttachmentView confirmUpload(UUID actorId, UUID sessionId, UUID uploadId) {
        if (uploadId == null) {
            throw QaAttachmentFailure.notFound();
        }
        requireWritableSession(ownedSession(actorId, sessionId));
        Instant now = clock.instant();
        QaAttachmentUploadEntity ticket = uploads.findByIdAndSessionId(uploadId, sessionId)
                .filter(upload -> upload.issuerId().equals(actorId))
                .orElseThrow(QaAttachmentFailure::notFound);
        ValidatedStoredObject validated = inspectUnconfirmedUpload(ticket, now);
        try {
            return require(transactions.execute(status -> confirmInTx(actorId, sessionId, uploadId, validated)));
        } catch (DataIntegrityViolationException race) {
            QaViews.AttachmentView existing = transactions.execute(status -> confirmedRaceView(actorId, sessionId,
                    uploadId));
            if (existing != null) {
                return existing;
            }
            throw QaAttachmentFailure.unavailable();
        }
    }

    private ValidatedStoredObject inspectUnconfirmedUpload(QaAttachmentUploadEntity ticket, Instant now) {
        if (ticket.confirmedAttachmentId() != null) {
            return null;
        }
        if (!ticket.latestSignatureExpiry().isAfter(now)) {
            throw QaAttachmentFailure.uploadMismatch("The upload ticket has expired.");
        }
        QaAttachmentObjectEntity object = objects.findById(ticket.objectId())
                .orElseThrow(QaAttachmentFailure::uploadNotFound);
        if (!object.issued()) {
            return null;
        }
        QaAttachmentStorage.ObjectStat stat;
        try {
            stat = storage.inspect(object.immutableKey(), ticket.declaredSize())
                    .orElseThrow(QaAttachmentFailure::uploadNotFound);
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        return validateStoredObject(ticket, stat, now);
    }

    public String openAttachment(UUID actorId, UUID sessionId, UUID attachmentId) {
        if (attachmentId == null) {
            throw QaAttachmentFailure.notFound();
        }
        ownedSession(actorId, sessionId);
        QaAttachmentEntity attachment = attachments.findByIdAndSessionId(attachmentId, sessionId)
                .orElseThrow(QaAttachmentFailure::notFound);
        Instant now = clock.instant();
        if (!attachment.availableAt(now)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        QaAttachmentObjectEntity object = objects.findById(attachment.objectId())
                .orElseThrow(QaAttachmentFailure::attachmentExpired);
        if (object.objectState() != QaAttachmentObjectState.CONFIRMED) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        QaAttachmentStorage.ObjectMeta meta;
        try {
            var found = storage.probe(object.immutableKey());
            if (found.isEmpty()) {
                markMissing(sessionId, attachmentId, now);
                throw QaAttachmentFailure.attachmentExpired();
            }
            meta = found.get();
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (!storedObjectMatches(attachment, meta)) {
            markMissing(sessionId, attachmentId, now);
            throw QaAttachmentFailure.attachmentExpired();
        }
        Instant signedExpiry = now.plusSeconds(readUrlTtlSeconds);
        Instant expiry = meta.expiresAt();
        if (expiry != null && !expiry.isAfter(attachment.storedAt())) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        if (!java.util.Objects.equals(expiry, attachment.expiresAt())) {
            syncExpiry(sessionId, attachmentId, expiry);
        }
        if (expiry != null && signedExpiry.isAfter(expiry)) {
            signedExpiry = expiry;
        }
        if (!signedExpiry.isAfter(now)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        return signRead(object, signedExpiry);
    }

    private void syncExpiry(UUID sessionId, UUID attachmentId, Instant expiry) {
        transactions.executeWithoutResult(status -> {
            var current = attachments.findLocked(attachmentId, sessionId)
                    .orElseThrow(QaAttachmentFailure::notFound);
            if (!current.availableAt(clock.instant())) {
                throw QaAttachmentFailure.attachmentExpired();
            }
            if (!java.util.Objects.equals(expiry, current.expiresAt())) {
                current.syncExpiry(expiry);
                if (expiry != null) {
                    tasks.cleanupAttachment(attachmentId, expiry);
                }
            }
        });
    }

    private static boolean storedObjectMatches(QaAttachmentEntity attachment,
            QaAttachmentStorage.ObjectMeta meta) {
        return meta.sizeBytes() == attachment.sizeBytes()
                && contentTypeCompatible(meta.contentType(), attachment.mediaType());
    }

    private String signRead(QaAttachmentObjectEntity object, Instant signedExpiry) {
        String url;
        try {
            url = storage.signGet(object.immutableKey(), signedExpiry);
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        if (url == null || url.isBlank()) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        return url;
    }

    private UploadTicket beginInTx(UUID actorId, UUID sessionId, Validated validated, String specHash) {
        revalidateSessionInTx(actorId, sessionId);
        QaAttachmentUploadEntity existing = uploads
                .findLockedByRequest(actorId, sessionId, validated.requestId())
                .orElse(null);
        if (existing != null) {
            if (!existing.specHash().equals(specHash)) {
                throw QaAttachmentFailure.requestReused();
            }
            if (existing.confirmedAttachmentId() != null) {
                throw QaAttachmentFailure.uploadAlreadyConfirmed();
            }
            QaAttachmentObjectEntity object = objects.findLocked(existing.objectId())
                    .orElseThrow(QaAttachmentFailure::uploadNotFound);
            if (!object.issued()) {
                throw QaAttachmentFailure.uploadMismatch("The upload has expired.");
            }
            Instant txNow = clock.instant();
            Instant expiry = issueExpiry(txNow, existing.createdAt());
            if (!expiry.isAfter(txNow)) {
                throw QaAttachmentFailure.uploadMismatch("The upload has expired.");
            }
            return reissue(existing, object, expiry);
        }
        Instant txNow = clock.instant();
        UUID objectId = UUID.randomUUID();
        String objectKey = storage.allocateKey(objectId);
        Instant expiry = issueExpiry(txNow, txNow);
        if (!expiry.isAfter(txNow)) {
            throw QaAttachmentFailure.uploadMismatch("The upload has expired.");
        }
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(objectId, objectKey, validated.mediaType(),
                txNow);
        objects.save(object);
        QaAttachmentUploadEntity ticket = new QaAttachmentUploadEntity(UUID.randomUUID(), sessionId, actorId,
                validated.requestId(), objectId, validated.sizeBytes(), validated.filename(), validated.mediaType(),
                "SHA-256", validated.checksum(), specHash, expiry, txNow);
        uploads.save(ticket);
        tasks.cleanupUpload(ticket.id(), expiry.plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        QaAttachmentStorage.SignedUpload signed = signPut(objectKey, validated.mediaType(), validated.sizeBytes(),
                expiry);
        return new UploadTicket(ticket.id(), signed.url(), signed.requiredHeaders(), expiry);
    }

    private UploadTicket reissue(QaAttachmentUploadEntity ticket, QaAttachmentObjectEntity object, Instant expiry) {
        QaAttachmentStorage.SignedUpload signed = signPut(object.immutableKey(), ticket.mediaType(),
                ticket.declaredSize(), expiry);
        ticket.renew(expiry);
        uploads.save(ticket);
        tasks.cleanupUpload(ticket.id(), expiry.plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        return new UploadTicket(ticket.id(), signed.url(), signed.requiredHeaders(), expiry);
    }

    private Instant issueExpiry(Instant now, Instant windowStart) {
        Instant signatureExpiry = now.plusSeconds(uploadUrlTtlSeconds);
        Instant windowEnd = windowStart.plusSeconds(uploadWindowSeconds);
        return signatureExpiry.isBefore(windowEnd) ? signatureExpiry : windowEnd;
    }

    private QaViews.AttachmentView confirmInTx(UUID actorId, UUID sessionId, UUID uploadId,
            ValidatedStoredObject validated) {
        revalidateSessionInTx(actorId, sessionId);
        QaAttachmentUploadEntity ticket = uploads.findLocked(uploadId, sessionId)
                .filter(upload -> upload.issuerId().equals(actorId))
                .orElseThrow(QaAttachmentFailure::notFound);
        Instant txNow = clock.instant();
        if (ticket.confirmedAttachmentId() != null) {
            return existingView(ticket, txNow);
        }
        if (!ticket.latestSignatureExpiry().isAfter(txNow)) {
            throw QaAttachmentFailure.uploadMismatch("The upload ticket has expired.");
        }
        QaAttachmentObjectEntity object = objects.findLocked(ticket.objectId())
                .orElseThrow(QaAttachmentFailure::uploadNotFound);
        txNow = clock.instant();
        if (!ticket.latestSignatureExpiry().isAfter(txNow)) {
            throw QaAttachmentFailure.uploadMismatch("The upload ticket has expired.");
        }
        if (!object.issued()) {
            return confirmedObjectView(ticket, object, txNow);
        }
        if (validated == null) {
            throw QaAttachmentFailure.uploadNotFound();
        }
        if (validated.expiresAt() != null && !validated.expiresAt().isAfter(txNow)) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded attachment has expired.");
        }
        UUID attachmentId = UUID.randomUUID();
        QaAttachmentEntity attachment = new QaAttachmentEntity(attachmentId, sessionId, object.id(),
                ticket.filename(), ticket.mediaType(), validated.sizeBytes(), validated.storedAt(),
                validated.expiresAt());
        attachments.save(attachment);
        object.confirm(validated.sizeBytes(), validated.checksum(), ticket.mediaType());
        objects.save(object);
        ticket.confirm(attachmentId);
        uploads.save(ticket);
        if (validated.expiresAt() != null) {
            tasks.cleanupAttachment(attachmentId, validated.expiresAt());
        }
        return view(attachment, txNow);
    }

    private QaViews.AttachmentView confirmedRaceView(UUID actorId, UUID sessionId, UUID uploadId) {
        revalidateSessionInTx(actorId, sessionId);
        Instant now = clock.instant();
        QaAttachmentUploadEntity ticket = uploads.findByIdAndSessionId(uploadId, sessionId)
                .filter(upload -> upload.issuerId().equals(actorId))
                .orElseThrow(QaAttachmentFailure::notFound);
        if (ticket.confirmedAttachmentId() != null) {
            return existingView(ticket, now);
        }
        return attachments.findByObjectId(ticket.objectId())
                .filter(attachment -> attachment.sessionId().equals(sessionId))
                .map(attachment -> view(attachment, now))
                .orElse(null);
    }

    private QaViews.AttachmentView existingView(QaAttachmentUploadEntity ticket, Instant now) {
        if (ticket.confirmedAttachmentId() == null) {
            throw QaAttachmentFailure.uploadNotFound();
        }
        QaAttachmentEntity attachment = attachments.findByIdAndSessionId(ticket.confirmedAttachmentId(),
                ticket.sessionId()).orElseThrow(QaAttachmentFailure::uploadNotFound);
        return view(attachment, now);
    }

    private QaViews.AttachmentView confirmedObjectView(QaAttachmentUploadEntity ticket,
            QaAttachmentObjectEntity object, Instant now) {
        if (ticket.confirmedAttachmentId() != null) {
            return existingView(ticket, now);
        }
        QaAttachmentEntity attachment = attachments.findByObjectId(object.id())
                .filter(found -> found.sessionId().equals(ticket.sessionId()))
                .orElseThrow(QaAttachmentFailure::uploadNotFound);
        return view(attachment, now);
    }

    private void markMissing(UUID sessionId, UUID attachmentId, Instant now) {
        transactions.executeWithoutResult(status -> {
            QaAttachmentEntity attachment = attachments.findLocked(attachmentId, sessionId).orElse(null);
            if (attachment == null) {
                return;
            }
            boolean changed = attachment.objectMissingAt() == null;
            attachment.markObjectMissing(now);
            QaAttachmentObjectEntity object = objects.findLocked(attachment.objectId()).orElse(null);
            if (object != null && object.objectState() == QaAttachmentObjectState.CONFIRMED) {
                object.deleted();
                objects.save(object);
            }
            if (changed && tasks != null) {
                tasks.cleanupAttachment(attachmentId, now);
            }
        });
    }

    private QaViews.SessionSnapshot ownedSession(UUID actorId, UUID sessionId) {
        if (actorId == null || sessionId == null) {
            throw QaAttachmentFailure.notFound();
        }
        QaPorts.QaReadPort reads = readPorts == null ? null : readPorts.getIfAvailable();
        if (reads == null) {
            throw QaAttachmentFailure.unavailable();
        }
        QaViews.SessionSnapshot snapshot;
        try {
            snapshot = reads.readOwnedSnapshot(actorId, sessionId, null);
        } catch (QaFailure failure) {
            throw mapSessionFailure(failure);
        }
        if (snapshot == null) {
            throw QaAttachmentFailure.notFound();
        }
        return snapshot;
    }

    private static RuntimeException mapSessionFailure(QaFailure failure) {
        if (failure.status() == 404) {
            return QaAttachmentFailure.notFound();
        }
        if ("SESSION_ARCHIVED".equals(failure.code())) {
            return QaAttachmentFailure.sessionArchived();
        }
        if (failure.status() >= 500) {
            return QaAttachmentFailure.unavailable();
        }
        return failure;
    }

    private static void requireWritableSession(QaViews.SessionSnapshot session) {
        if (session.archivedAt() != null) {
            throw QaAttachmentFailure.sessionArchived();
        }
    }

    private void revalidateSessionInTx(UUID actorId, UUID sessionId) {
        QaAttachmentSessionGuard.SessionWriteState state =
                sessionGuard.lockOwnedForAttachmentWriteInTx(actorId, sessionId);
        if (state == null || state == QaAttachmentSessionGuard.SessionWriteState.MISSING) {
            throw QaAttachmentFailure.notFound();
        }
        if (state == QaAttachmentSessionGuard.SessionWriteState.ARCHIVED) {
            throw QaAttachmentFailure.sessionArchived();
        }
    }

    private QaAttachmentStorage.SignedUpload signPut(String objectKey, String mediaType, long sizeBytes,
            Instant expiry) {
        try {
            QaAttachmentStorage.SignedUpload signed = storage.signPut(objectKey, mediaType, sizeBytes, expiry);
            if (signed == null || signed.url() == null || signed.url().isBlank()) {
                throw QaAttachmentFailure.storageUnavailable();
            }
            return signed;
        } catch (RuntimeException unavailable) {
            if (unavailable instanceof QaAttachmentFailure failure) {
                throw failure;
            }
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    private ValidatedStoredObject validateStoredObject(QaAttachmentUploadEntity ticket,
            QaAttachmentStorage.ObjectStat stat, Instant now) {
        if (stat.sizeBytes() != ticket.declaredSize() || stat.sizeBytes() > maxBytes) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded size does not match.");
        }
        if (stat.lastModified() == null) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        byte[] content = stat.content();
        if (content.length != stat.sizeBytes()) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (stat.checksum() == null || !ticket.checksum().equalsIgnoreCase(stat.checksum())) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded checksum does not match.");
        }
        if (!ticket.checksum().equalsIgnoreCase(sha256Hex(content))) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded checksum does not match.");
        }
        if (!contentTypeCompatible(stat.contentType(), ticket.mediaType())) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded content type does not match.");
        }
        validator.validate(ticket.mediaType(), content, limits);
        Instant storedAt = stat.lastModified();
        Instant expiresAt = stat.expiresAt();
        if (expiresAt != null && (!expiresAt.isAfter(now) || !expiresAt.isAfter(storedAt))) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded attachment has expired.");
        }
        return new ValidatedStoredObject(stat.sizeBytes(), stat.checksum(), storedAt, expiresAt);
    }

    private Validated validate(BeginUpload request) {
        if (request == null || request.requestId() == null || request.fileSpec() == null) {
            throw QaAttachmentFailure.invalidRequest("The upload request is incomplete.");
        }
        String filename = request.filename() == null ? "" : request.filename().trim();
        if (filename.isEmpty() || filename.codePointCount(0, filename.length()) > FILE_NAME_MAX_CHARS) {
            throw QaAttachmentFailure.invalidRequest("The file name is invalid.");
        }
        FileSpec spec = request.fileSpec();
        String mediaType = normalizeMediaType(spec.mediaType());
        if (!SUPPORTED_MEDIA_TYPES.contains(mediaType)) {
            throw QaAttachmentFailure.invalidRequest("The file type is not supported.");
        }
        if (spec.sizeBytes() < 1 || spec.sizeBytes() > maxBytes) {
            throw QaAttachmentFailure.invalidRequest("The file size is not allowed.");
        }
        String algorithm = normalizeAlgorithm(spec.checksumAlgorithm());
        if (algorithm == null) {
            throw QaAttachmentFailure.invalidRequest("Only SHA-256 checksums are supported.");
        }
        String checksum = spec.checksum() == null ? "" : spec.checksum().trim().toLowerCase(Locale.ROOT);
        if (!checksum.matches("[0-9a-f]{64}")) {
            throw QaAttachmentFailure.invalidRequest("The checksum is invalid.");
        }
        return new Validated(request.requestId(), filename, mediaType, spec.sizeBytes(), checksum);
    }

    private static String normalizeAlgorithm(String algorithm) {
        if (algorithm == null) {
            return null;
        }
        String normalized = algorithm.trim().toUpperCase(Locale.ROOT).replace("-", "");
        return "SHA256".equals(normalized) ? "SHA-256" : null;
    }

    private static String normalizeMediaType(String mediaType) {
        if (mediaType == null) {
            return "";
        }
        String normalized = mediaType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "image/jpg".equals(normalized) ? "image/jpeg" : normalized;
    }

    private static boolean contentTypeCompatible(String stored, String declared) {
        if (stored == null || stored.isBlank()) {
            return true;
        }
        return normalizeMediaType(stored).equals(declared);
    }

    private static String specHash(Validated validated) {
        String value = validated.requestId() + "|" + validated.filename() + "|" + validated.mediaType() + "|"
                + validated.sizeBytes() + "|" + validated.checksum();
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    private static QaViews.AttachmentView view(QaAttachmentEntity attachment, Instant now) {
        return new QaViews.AttachmentView(attachment.id(), attachment.filename(), attachment.mediaType(),
                attachment.sizeBytes(), attachment.expiresAt(), attachment.availableAt(now) ? "AVAILABLE" : "EXPIRED");
    }

    private static <T> T require(T value) {
        if (value == null) {
            throw QaAttachmentFailure.unavailable();
        }
        return value;
    }

    private record Validated(UUID requestId, String filename, String mediaType, long sizeBytes, String checksum) { }

    public long maxBytes() {
        return maxBytes;
    }
}
