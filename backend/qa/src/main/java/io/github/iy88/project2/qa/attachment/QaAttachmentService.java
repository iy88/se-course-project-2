package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Issues, confirms, opens and expires temporary QA attachments. Provider calls (storage stat and
 * signing) stay outside database transactions; each state change revalidates the ticket, object
 * and expiry under row locks.
 */
@Service
public class QaAttachmentService {
    private static final Duration UPLOAD_SIGNATURE_TTL = Duration.ofMinutes(15);
    private static final Duration READ_URL_TTL = Duration.ofMinutes(5);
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
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final long ttlSeconds;
    private final long maxBytes;

    public QaAttachmentService(QaAttachmentUploadRepository uploads, QaAttachmentObjectRepository objects,
            QaAttachmentRepository attachments, QaAttachmentStorage storage, QaAttachmentTasks tasks,
            ObjectProvider<QaPorts.QaReadPort> readPorts, PlatformTransactionManager transactionManager,
            Clock clock, @Value("${QA_ATTACHMENT_TTL_SECONDS:86400}") long ttlSeconds,
            @Value("${QA_ATTACHMENT_MAX_BYTES:10485760}") long maxBytes) {
        if (ttlSeconds < 1 || maxBytes < 1) {
            throw new IllegalArgumentException("QA attachment limits must be positive.");
        }
        this.uploads = uploads;
        this.objects = objects;
        this.attachments = attachments;
        this.storage = storage;
        this.tasks = tasks;
        this.readPorts = readPorts;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.ttlSeconds = ttlSeconds;
        this.maxBytes = maxBytes;
    }

    public record FileSpec(String mediaType, long sizeBytes, String checksumAlgorithm, String checksum) { }

    public record BeginUpload(UUID requestId, String filename, FileSpec fileSpec) { }

    public record UploadTicket(UUID uploadId, String putUrl, Map<String, String> requiredHeaders,
            Instant uploadExpiresAt) { }

    public UploadTicket beginUpload(UUID actorId, UUID sessionId, BeginUpload request) {
        Validated validated = validate(request);
        QaViews.SessionSnapshot session = ownedSession(actorId, sessionId);
        if (session.archivedAt() != null) {
            throw QaAttachmentFailure.sessionArchived();
        }
        String specHash = specHash(validated);
        Instant now = clock.instant();
        try {
            return require(transactions.execute(status -> beginInTx(actorId, sessionId, validated, specHash, now)));
        } catch (DataIntegrityViolationException race) {
            try {
                return require(transactions.execute(status -> beginInTx(actorId, sessionId, validated, specHash, now)));
            } catch (DataIntegrityViolationException conflict) {
                throw QaAttachmentFailure.unavailable();
            }
        }
    }

    public QaViews.AttachmentView confirmUpload(UUID actorId, UUID sessionId, UUID uploadId) {
        if (uploadId == null) {
            throw QaAttachmentFailure.notFound();
        }
        QaViews.SessionSnapshot session = ownedSession(actorId, sessionId);
        if (session.archivedAt() != null) {
            throw QaAttachmentFailure.sessionArchived();
        }
        Instant now = clock.instant();
        QaAttachmentUploadEntity ticket = uploads.findByIdAndSessionId(uploadId, sessionId)
                .filter(upload -> upload.issuerId().equals(actorId))
                .orElseThrow(QaAttachmentFailure::notFound);
        if (ticket.confirmedAttachmentId() != null) {
            return existingView(ticket, now);
        }
        if (!ticket.latestSignatureExpiry().isAfter(now)) {
            throw QaAttachmentFailure.uploadMismatch("The upload ticket has expired.");
        }
        QaAttachmentObjectEntity object = objects.findById(ticket.objectId())
                .orElseThrow(QaAttachmentFailure::uploadNotFound);
        if (!object.issued()) {
            return confirmedObjectView(ticket, object, now);
        }
        QaAttachmentStorage.ObjectStat stat;
        try {
            stat = storage.stat(object.immutableKey()).orElseThrow(QaAttachmentFailure::uploadNotFound);
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        validateStoredObject(ticket, stat);
        try {
            return require(transactions.execute(status -> confirmInTx(actorId, sessionId, uploadId, stat, now)));
        } catch (DataIntegrityViolationException race) {
            QaViews.AttachmentView existing = transactions.execute(status -> confirmedRaceView(actorId, sessionId,
                    uploadId, now));
            if (existing != null) {
                return existing;
            }
            throw QaAttachmentFailure.unavailable();
        }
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
        QaAttachmentStorage.ObjectStat stat;
        try {
            var found = storage.stat(object.immutableKey());
            if (found.isEmpty()) {
                markMissing(actorId, sessionId, attachmentId, now);
                throw QaAttachmentFailure.attachmentExpired();
            }
            stat = found.get();
        } catch (IOException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
        if (stat.sizeBytes() != attachment.sizeBytes() || object.checksum() == null
                || !object.checksum().equalsIgnoreCase(stat.checksum())) {
            markMissing(actorId, sessionId, attachmentId, now);
            throw QaAttachmentFailure.attachmentExpired();
        }
        Instant signedExpiry = now.plus(READ_URL_TTL);
        if (signedExpiry.isAfter(attachment.expiresAt())) {
            signedExpiry = attachment.expiresAt();
        }
        if (!signedExpiry.isAfter(now)) {
            throw QaAttachmentFailure.attachmentExpired();
        }
        try {
            String url = storage.signGet(object.immutableKey(), signedExpiry);
            if (url == null || url.isBlank()) {
                throw QaAttachmentFailure.storageUnavailable();
            }
            return url;
        } catch (RuntimeException unavailable) {
            if (unavailable instanceof QaAttachmentFailure failure) {
                throw failure;
            }
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    private UploadTicket beginInTx(UUID actorId, UUID sessionId, Validated validated, String specHash, Instant now) {
        QaAttachmentUploadEntity existing = uploads
                .findByIssuerIdAndSessionIdAndRequestId(actorId, sessionId, validated.requestId())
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
            return reissue(existing, object, now);
        }
        UUID objectId = UUID.randomUUID();
        String objectKey = storage.allocateKey(objectId);
        Instant expiry = now.plus(UPLOAD_SIGNATURE_TTL);
        QaAttachmentObjectEntity object = new QaAttachmentObjectEntity(objectId, objectKey, validated.mediaType(),
                now);
        objects.save(object);
        QaAttachmentUploadEntity ticket = new QaAttachmentUploadEntity(UUID.randomUUID(), sessionId, actorId,
                validated.requestId(), objectId, validated.sizeBytes(), validated.filename(), validated.mediaType(),
                "SHA-256", validated.checksum(), specHash, expiry, now);
        uploads.save(ticket);
        tasks.cleanupUpload(ticket.id(), expiry.plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        QaAttachmentStorage.SignedUpload signed = signPut(objectKey, validated.mediaType(), validated.sizeBytes(),
                expiry);
        return new UploadTicket(ticket.id(), signed.url(), signed.requiredHeaders(), expiry);
    }

    private UploadTicket reissue(QaAttachmentUploadEntity ticket, QaAttachmentObjectEntity object, Instant now) {
        Instant expiry = now.plus(UPLOAD_SIGNATURE_TTL);
        QaAttachmentStorage.SignedUpload signed = signPut(object.immutableKey(), ticket.mediaType(),
                ticket.declaredSize(), expiry);
        ticket.renew(expiry);
        uploads.save(ticket);
        tasks.cleanupUpload(ticket.id(), expiry.plus(QaAttachmentCleanup.UPLOAD_CLEANUP_GRACE));
        return new UploadTicket(ticket.id(), signed.url(), signed.requiredHeaders(), expiry);
    }

    private QaViews.AttachmentView confirmInTx(UUID actorId, UUID sessionId, UUID uploadId,
            QaAttachmentStorage.ObjectStat stat, Instant now) {
        QaAttachmentUploadEntity ticket = uploads.findLocked(uploadId, sessionId)
                .filter(upload -> upload.issuerId().equals(actorId))
                .orElseThrow(QaAttachmentFailure::notFound);
        if (ticket.confirmedAttachmentId() != null) {
            return existingView(ticket, now);
        }
        if (!ticket.latestSignatureExpiry().isAfter(now)) {
            throw QaAttachmentFailure.uploadMismatch("The upload ticket has expired.");
        }
        QaAttachmentObjectEntity object = objects.findLocked(ticket.objectId())
                .orElseThrow(QaAttachmentFailure::uploadNotFound);
        if (!object.issued()) {
            QaAttachmentEntity existing = attachments.findByObjectId(object.id()).orElse(null);
            if (existing != null && existing.sessionId().equals(sessionId)) {
                return view(existing, now);
            }
            throw QaAttachmentFailure.uploadNotFound();
        }
        validateStoredObject(ticket, stat);
        UUID attachmentId = UUID.randomUUID();
        Instant expiresAt = now.plusSeconds(ttlSeconds);
        QaAttachmentEntity attachment = new QaAttachmentEntity(attachmentId, sessionId, object.id(),
                ticket.filename(), ticket.mediaType(), stat.sizeBytes(), now, expiresAt);
        attachments.save(attachment);
        object.confirm(stat.sizeBytes(), stat.checksum(), ticket.mediaType());
        objects.save(object);
        ticket.confirm(attachmentId);
        uploads.save(ticket);
        tasks.cleanupAttachment(attachmentId, expiresAt);
        return view(attachment, now);
    }

    private QaViews.AttachmentView confirmedRaceView(UUID actorId, UUID sessionId, UUID uploadId, Instant now) {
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

    private void markMissing(UUID actorId, UUID sessionId, UUID attachmentId, Instant now) {
        transactions.executeWithoutResult(status -> {
            QaAttachmentEntity attachment = attachments.findLocked(attachmentId, sessionId).orElse(null);
            if (attachment == null) {
                return;
            }
            QaAttachmentObjectEntity object = objects.findLocked(attachment.objectId()).orElse(null);
            attachment.markObjectMissing(now);
            if (object != null && object.objectState() == QaAttachmentObjectState.CONFIRMED) {
                object.deleted();
            }
        });
    }

    private QaViews.SessionSnapshot ownedSession(UUID actorId, UUID sessionId) {
        QaPorts.QaReadPort reads = readPorts.getIfAvailable();
        if (reads == null) {
            throw QaAttachmentFailure.unavailable();
        }
        QaViews.SessionSnapshot snapshot = reads.readOwnedSnapshot(actorId, sessionId, null);
        if (snapshot == null) {
            throw QaAttachmentFailure.notFound();
        }
        return snapshot;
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

    private void validateStoredObject(QaAttachmentUploadEntity ticket, QaAttachmentStorage.ObjectStat stat) {
        if (stat.sizeBytes() != ticket.declaredSize() || stat.sizeBytes() > maxBytes) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded size does not match.");
        }
        if (stat.checksum() == null || !ticket.checksum().equalsIgnoreCase(stat.checksum())) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded checksum does not match.");
        }
        if (!contentTypeCompatible(stat.contentType(), ticket.mediaType())) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded content type does not match.");
        }
        if (!magicMatches(ticket.mediaType(), stat.header())) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
        }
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
        String normalized = normalizeMediaType(stored);
        return normalized.equals(declared)
                || (declared.startsWith("image/") && normalized.startsWith("image/"));
    }

    private static boolean magicMatches(String mediaType, byte[] header) {
        if (header == null || header.length == 0) {
            return false;
        }
        return switch (mediaType) {
            case "application/pdf" -> startsWith(header, new byte[] {'%', 'P', 'D', 'F', '-'});
            case "image/png" -> startsWith(header, new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
            case "image/jpeg" -> startsWith(header, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                startsWith(header, new byte[] {'P', 'K', 0x03, 0x04})
                        || startsWith(header, new byte[] {'P', 'K', 0x05, 0x06})
                        || startsWith(header, new byte[] {'P', 'K', 0x07, 0x08});
            case "text/plain", "text/markdown", "text/csv" -> !containsNul(header);
            default -> false;
        };
    }

    private static boolean startsWith(byte[] value, byte[] prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (value[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsNul(byte[] value) {
        for (byte item : value) {
            if (item == 0) {
                return true;
            }
        }
        return false;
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
}
