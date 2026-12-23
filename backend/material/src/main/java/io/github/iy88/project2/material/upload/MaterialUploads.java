package io.github.iy88.project2.material.upload;

import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues and confirms direct uploads to the private material bucket. Signing is local; only the
 * confirmation path performs a provider HEAD call, and that call happens outside the transaction.
 */
@Service
public class MaterialUploads {
    /** Formats accepted by the I02 material pipeline. Extension names never grant support. */
    public static final Set<String> SUPPORTED_MEDIA_TYPES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "image/png",
            "image/jpeg");

    private final MaterialObjectRepository objects;
    private final MaterialUploadTicketRepository tickets;
    private final MaterialFileRepository files;
    private final MaterialVersionRepository versions;
    private final MaterialRepository materials;
    private final MaterialObjectStorage storage;
    private final MaterialExtractions extractions;
    private final MaterialTasks tasks;
    private final int maxFileNameChars;
    private final long maxUploadBytes;
    private final long ticketTtlSeconds;
    private final long readTtlSeconds;

    public MaterialUploads(MaterialObjectRepository objects, MaterialUploadTicketRepository tickets,
            MaterialFileRepository files, MaterialVersionRepository versions, MaterialRepository materials,
            MaterialObjectStorage storage, MaterialExtractions extractions, MaterialTasks tasks,
            @Value("${MATERIAL_MAX_UPLOAD_BYTES:104857600}") long maxUploadBytes,
            @Value("${MATERIAL_UPLOAD_TICKET_TTL_SECONDS:900}") long ticketTtlSeconds,
            @Value("${MATERIAL_READ_URL_TTL_SECONDS:300}") long readTtlSeconds,
            @Value("${MATERIAL_FILE_NAME_MAX_CHARS:255}") int maxFileNameChars) {
        if (maxUploadBytes < 1 || maxUploadBytes > Integer.MAX_VALUE || maxFileNameChars < 1
                || ticketTtlSeconds < 1 || readTtlSeconds < 1) {
            throw new IllegalArgumentException("Invalid material upload or signing limits.");
        }
        this.maxFileNameChars = maxFileNameChars;
        this.objects = objects;
        this.tickets = tickets;
        this.files = files;
        this.versions = versions;
        this.materials = materials;
        this.storage = storage;
        this.extractions = extractions;
        this.tasks = tasks;
        this.maxUploadBytes = maxUploadBytes;
        this.ticketTtlSeconds = ticketTtlSeconds;
        this.readTtlSeconds = readTtlSeconds;
    }

    public record Issued(MaterialViews.UploadTicket ticket, UUID uploadId, UUID fileId) { }

    public record ConfirmContext(UUID ticketId, UUID fileId, UUID objectId, String objectKey, String mediaType,
            long declaredSize, String checksumAlgorithm, String declaredChecksum) { }

    public record Confirmed(MaterialViews.ConfirmedUpload upload) { }

    /** Creates the only active file row of an editable version together with its upload ticket. */
    @Transactional
    public Issued issueForVersion(MaterialVersionEntity version, MaterialFileRequest request, UUID requestId,
            UUID actorId, Instant now) {
        validate(version, request);
        if (files.active(version.id(), true).isPresent()) {
            throw MaterialFailure.conflict("FILE_ALREADY_EXISTS", "The version already has a file.");
        }
        return issue(version, request, requestId, actorId, now);
    }

    /** Replaces the active file of an editable version; the replaced row keeps its own evidence. */
    @Transactional
    public Issued replace(MaterialVersionEntity version, MaterialFileRequest request, UUID replaceFileId,
            UUID actorId, Instant now) {
        validate(version, request);
        MaterialFileEntity active = files.active(version.id(), true)
                .orElseThrow(() -> MaterialFailure.conflict("NO_FILE", "The version has no file to replace."));
        if (replaceFileId == null || !active.id().equals(replaceFileId)) {
            throw MaterialFailure.conflict("FILE_BINDING_CHANGED", "The active file changed.");
        }
        if (active.objectId() != null) {
            objects.find(active.objectId(), true).ifPresent(object -> {
                object.cleanupPending();
                tasks.cleanup(object.id(), object.objectKey(), now);
            });
        }
        active.replace();
        files.flush();
        extractions.discardForReplacement(version.id());
        return issue(version, request, UUID.randomUUID(), actorId, now);
    }

    private Issued issue(MaterialVersionEntity version, MaterialFileRequest request, UUID requestId, UUID actorId,
            Instant now) {
        UUID objectId = UUID.randomUUID();
        String objectKey = storage.allocateKey(objectId);
        var object = new MaterialObjectEntity(objectId, objectKey, request.mediaType(), now);
        objects.persist(object);

        UUID ticketId = UUID.randomUUID();
        var ticket = new MaterialUploadTicketEntity(ticketId, objectId, actorId, version.id(),
                requestId, request.fileName(), request.sizeBytes(), request.mediaType(),
                request.checksumAlgorithm(), request.checksum(), now.plusSeconds(ticketTtlSeconds), now);
        tickets.persist(ticket);

        UUID fileId = UUID.randomUUID();
        var file = new MaterialFileEntity(fileId, version.id(), ticketId, request.fileName(), request.mediaType(),
                request.sizeBytes(), now);
        files.persist(file);

        MaterialObjectStorage.SignedUpload signed = storage.signPut(objectKey, request.mediaType(),
                request.sizeBytes(), ticket.expiresAt());
        return new Issued(new MaterialViews.UploadTicket(fileId, request.fileName(), ticketId, signed.url(),
                signed.requiredHeaders(), ticket.expiresAt()), ticketId, fileId);
    }

    private void validate(MaterialVersionEntity version, MaterialFileRequest request) {
        if (!version.status().editable()) {
            throw MaterialFailure.conflict("VERSION_FROZEN", "The material version is not editable.");
        }
        if (request.fileName() == null || request.fileName().isBlank()) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "A file name is required.");
        }
        if (request.fileName().codePointCount(0, request.fileName().length()) > maxFileNameChars) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "The file name is too long.");
        }
        if (!SUPPORTED_MEDIA_TYPES.contains(request.mediaType())) {
            throw MaterialFailure.conflict("UNSUPPORTED_FILE_TYPE", "The file type is not supported.");
        }
        if (request.sizeBytes() < 1 || request.sizeBytes() > maxUploadBytes) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "The declared file size is not allowed.");
        }
    }

    /** Reads the immutable ticket metadata needed for the provider HEAD call. */
    @Transactional(readOnly = true)
    public ConfirmContext beginConfirm(UUID actorId, boolean admin, UUID fileId, UUID uploadId, Instant now) {
        MaterialFileEntity file = files.require(fileId, false);
        MaterialUploadTicketEntity ticket = tickets.find(uploadId, false)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        requireIssuer(ticket, actorId);
        requireCurrentMaintainer(versions.require(file.versionId(), false), actorId, admin);
        if (ticket.expired(now)) {
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The upload ticket has expired.");
        }
        if (!file.uploadId().equals(ticket.id()) || !file.versionId().equals(ticket.versionId())) {
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The upload does not belong to this file.");
        }
        MaterialObjectEntity object = objects.find(ticket.objectId(), false)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        return new ConfirmContext(ticket.id(), fileId, object.id(), object.objectKey(), ticket.mediaType(),
                ticket.declaredSize(), ticket.checksumAlgorithm(), ticket.declaredChecksum());
    }

    /**
     * Applies the provider confirmation. Re-validates the ticket because the file or version may have
     * changed while the HEAD call was in flight.
     */
    @Transactional
    public Confirmed confirm(UUID actorId, boolean admin, ConfirmContext context,
            MaterialObjectStorage.ObjectStat stat, Instant now) {
        MaterialFileEntity file = files.require(context.fileId(), true);
        MaterialVersionEntity version = versions.require(file.versionId(), true);
        MaterialUploadTicketEntity ticket = tickets.find(context.ticketId(), true)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        requireIssuer(ticket, actorId);
        requireCurrentMaintainer(version, actorId, admin);
        if (!version.status().editable()) {
            throw MaterialFailure.conflict("VERSION_FROZEN", "The material version is not editable.");
        }
        if (!file.uploadId().equals(ticket.id())) {
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The upload does not belong to this file.");
        }
        if (file.uploadState() == MaterialUploadState.CONFIRMED) {
            return new Confirmed(new MaterialViews.ConfirmedUpload(file.id(), file.objectId(), "CONFIRMED",
                    file.extractionState().name()));
        }
        if (ticket.expired(now)) {
            file.fail();
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The upload ticket has expired.");
        }
        if (stat.sizeBytes() != ticket.declaredSize()) {
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The uploaded size does not match.");
        }
        if (!mediaTypeCompatible(stat.contentType(), ticket.mediaType())) {
            throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The uploaded content type does not match.");
        }
        if (ticket.declaredChecksum() != null && !ticket.declaredChecksum().isBlank()) {
            String algorithm = ticket.checksumAlgorithm() == null ? "SHA-256" : ticket.checksumAlgorithm();
            if (!"SHA-256".equalsIgnoreCase(algorithm) || !ticket.declaredChecksum().equalsIgnoreCase(stat.checksum())) {
                throw MaterialFailure.conflict("UPLOAD_MISMATCH", "The uploaded checksum does not match.");
            }
        }
        MaterialObjectEntity object = objects.find(ticket.objectId(), true)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        object.confirm(stat.sizeBytes(), stat.checksum(), "SHA-256", stat.contentType());
        file.confirm(object.id(), stat.sizeBytes(), stat.checksum());
        String fingerprint = MaterialExtractions.fingerprint(file);
        extractions.schedule(version, file, fingerprint, now);
        return new Confirmed(new MaterialViews.ConfirmedUpload(file.id(), object.id(), "CONFIRMED",
                MaterialExtractionState.WAITING.name()));
    }

    private static void requireIssuer(MaterialUploadTicketEntity ticket, UUID actorId) {
        if (!ticket.issuerId().equals(actorId)) {
            throw MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found.");
        }
    }

    private void requireCurrentMaintainer(MaterialVersionEntity version, UUID actorId, boolean admin) {
        MaterialEntity material = materials.require(version.materialId(), false);
        if (!admin && !material.currentMaintainerId().equals(actorId)) {
            throw MaterialFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
    }

    private static boolean mediaTypeCompatible(String stored, String declared) {
        if (stored == null || stored.isBlank()) {
            return true;
        }
        String normalized = stored.split(";", 2)[0].trim();
        return normalized.equalsIgnoreCase(declared)
                || (declared.startsWith("image/") && normalized.startsWith("image/"));
    }

    /**
     * Re-signs the existing upload of an idempotently replayed creation. The object key and ticket
     * stay stable; only the signature window is extended.
     */
    @Transactional
    public Issued reissue(UUID fileId, UUID actorId, Instant now) {
        MaterialFileEntity file = files.require(fileId, true);
        MaterialUploadTicketEntity ticket = tickets.find(file.uploadId(), true)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        requireIssuer(ticket, actorId);
        MaterialObjectEntity object = objects.find(ticket.objectId(), false)
                .orElseThrow(() -> MaterialFailure.conflict("UPLOAD_NOT_FOUND", "The upload was not found."));
        ticket.renew(now.plusSeconds(ticketTtlSeconds));
        MaterialObjectStorage.SignedUpload signed = storage.signPut(object.objectKey(), ticket.mediaType(),
                ticket.declaredSize(), ticket.expiresAt());
        return new Issued(new MaterialViews.UploadTicket(file.id(), file.fileName(), ticket.id(), signed.url(),
                signed.requiredHeaders(), ticket.expiresAt()), ticket.id(), file.id());
    }

    /** Records a terminal upload failure so the authoring UI can retry the single item. */
    @Transactional
    public void failUpload(UUID actorId, UUID fileId, Instant now) {
        MaterialFileEntity file = files.require(fileId, true);
        MaterialUploadTicketEntity ticket = tickets.find(file.uploadId(), true).orElse(null);
        if (ticket == null || !ticket.issuerId().equals(actorId)) {
            return;
        }
        if (file.uploadState() == MaterialUploadState.ISSUED) {
            file.fail();
        }
    }

    /** Short-lived preview signature for the exact confirmed file of the exact version. */
    @Transactional(readOnly = true)
    public String previewUrl(UUID versionId, UUID fileId, Instant now) {
        MaterialFileEntity file = files.require(fileId, false);
        if (!file.versionId().equals(versionId)) {
            throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
        }
        if (file.uploadState() != MaterialUploadState.CONFIRMED || file.objectId() == null) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The file is not confirmed.");
        }
        MaterialObjectEntity object = objects.find(file.objectId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found."));
        return storage.signGet(object.objectKey(), now.plusSeconds(readTtlSeconds));
    }

    /** Reads the private object key inside the caller's read transaction. */
    @Transactional(readOnly = true)
    public String objectKey(UUID objectId) {
        MaterialObjectEntity object = objects.find(objectId, false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found."));
        return object.objectKey();
    }

    /** Signs locally outside any database transaction; callers revalidate before committing access. */
    public String signObject(String objectKey, Instant now) {
        return storage.signGet(objectKey, now.plusSeconds(readTtlSeconds));
    }

    public String signDownload(String objectKey, String fileName, Instant now) {
        return storage.signDownload(objectKey, fileName, now.plusSeconds(readTtlSeconds));
    }

    /** Signs the confirmed original of an already authorized read; never records an access fact. */
    @Transactional(readOnly = true)
    public String signConfirmed(UUID objectId, Instant now) {
        MaterialObjectEntity object = objects.find(objectId, false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found."));
        return storage.signGet(object.objectKey(), now.plusSeconds(readTtlSeconds));
    }
}
