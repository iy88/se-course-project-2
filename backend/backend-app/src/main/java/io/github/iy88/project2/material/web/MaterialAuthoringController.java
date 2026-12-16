package io.github.iy88.project2.material.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.upload.MaterialFileRequest;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialVersions;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Authoring endpoints M-01, M-02, M-03, M-04, M-06, M-07, M-18, M-19 and managed preview. */
@RestController
@RequestMapping("/api/v1")
@ApiAccess(minimum = AccessLevel.TEACHER)
@MaterialApi
public class MaterialAuthoringController {
    private final MaterialVersions versions;
    private final MaterialUploads uploads;
    private final MaterialObjectStorage storage;
    private final MaterialExtractions extractions;
    private final Clock clock;

    public MaterialAuthoringController(MaterialVersions versions, MaterialUploads uploads,
            MaterialObjectStorage storage, MaterialExtractions extractions, Clock clock) {
        this.versions = versions;
        this.uploads = uploads;
        this.storage = storage;
        this.extractions = extractions;
        this.clock = clock;
    }

    @PostMapping("/materials")
    @ResponseStatus(HttpStatus.CREATED)
    public MaterialViews.Created create(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CreateRequest request) {
        UUID requestId = optionalKey(idempotencyKey);
        return versions.create(identity.accountId(), admin(identity), request.name(), request.versionNote(),
                file(request.file()), requestId, now());
    }

    @PostMapping("/materials/{materialId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public MaterialViews.VersionCreated newVersion(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestBody VersionCreateRequest request) {
        return versions.newVersion(identity.accountId(), admin(identity), materialId, request.versionNote(),
                file(request.file()), now());
    }

    @PostMapping("/material-versions/{versionId}/files")
    @ResponseStatus(HttpStatus.CREATED)
    public MaterialViews.UploadTicket issueFile(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestBody FileReplacementRequest request) {
        MaterialFileRequest file = new MaterialFileRequest(request.fileName(), request.mediaType(),
                request.sizeBytes(), request.checksumAlgorithm(), request.checksum());
        return versions.issueFile(identity.accountId(), admin(identity), versionId, file, request.replaceFileId(),
                now());
    }

    @PostMapping("/material-files/{fileId}/confirm")
    public MaterialViews.ConfirmedUpload confirm(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID fileId, @RequestBody ConfirmRequest request) {
        MaterialUploads.ConfirmContext context = uploads.beginConfirm(identity.accountId(), admin(identity), fileId,
                request.uploadId(), now());
        MaterialObjectStorage.ObjectStat stat;
        try {
            stat = storage.stat(context.objectKey());
        } catch (java.io.IOException missing) {
            uploads.failUpload(identity.accountId(), fileId, now());
            throw io.github.iy88.project2.material.kernel.MaterialFailure.conflict("UPLOAD_NOT_FOUND",
                    "The uploaded object was not found.");
        }
        return uploads.confirm(identity.accountId(), admin(identity), context, stat, now()).upload();
    }

    @PostMapping("/material-versions/{versionId}/submit")
    public MaterialViews.Version submit(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestBody(required = false) SubmitRequest request) {
        UUID feedbackId = request == null ? null : request.feedbackId();
        return versions.submit(identity.accountId(), admin(identity), versionId, feedbackId, now());
    }

    @PostMapping("/material-versions/{versionId}/withdraw")
    public MaterialViews.Version withdraw(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestBody(required = false) WithdrawalRequest request) {
        return versions.withdraw(identity.accountId(), admin(identity), versionId,
                request == null ? null : request.reason(), now());
    }

    @GetMapping("/material-versions/{versionId}/preview")
    public ResponseEntity<Void> preview(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestParam UUID fileId) {
        String url = versions.preview(identity.accountId(), admin(identity), versionId, fileId, now());
        return redirect(url);
    }

    @GetMapping("/materials/{materialId}/extraction")
    public MaterialViews.Extraction extraction(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestParam UUID versionId) {
        return versions.extraction(identity.accountId(), admin(identity), materialId, versionId);
    }

    @PostMapping("/material-versions/{versionId}/extraction/retry")
    public ResponseEntity<MaterialViews.Extraction> retryExtraction(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestBody(required = false) ExtractionRetryRequest request) {
        UUID fileId = request == null ? null : request.fileId();
        var extraction = versions.retryExtraction(identity.accountId(), admin(identity), versionId, fileId, now());
        MaterialViews.Extraction view = extractions.view(versionId);
        HttpStatus status = extraction.status() == io.github.iy88.project2.material.kernel.MaterialExtractionState
                .READY ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(view);
    }

    static ResponseEntity<Void> redirect(String url) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url))
                .header("Cache-Control", "private, no-store").build();
    }

    static UUID optionalKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            throw new io.github.iy88.project2.http.ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "The idempotency key is not valid.");
        }
    }

    static boolean admin(SessionAccess.Identity identity) {
        return identity.accessLevel() == AccessLevel.ADMIN;
    }

    private Instant now() {
        return clock.instant();
    }

    private static MaterialFileRequest file(FileInput input) {
        return new MaterialFileRequest(input.fileName(), input.mediaType(), input.sizeBytes(),
                input.checksumAlgorithm(), input.checksum());
    }

    public record FileInput(String fileName, String mediaType, long sizeBytes, String checksumAlgorithm,
            String checksum) { }

    public record CreateRequest(String name, String versionNote, FileInput file) { }

    public record VersionCreateRequest(String versionNote, FileInput file) { }

    public record FileReplacementRequest(String fileName, String mediaType, long sizeBytes,
            String checksumAlgorithm, String checksum, UUID replaceFileId) { }

    public record ConfirmRequest(UUID uploadId) { }

    public record SubmitRequest(UUID feedbackId) { }

    public record WithdrawalRequest(String reason) { }

    public record ExtractionRetryRequest(UUID fileId) { }
}
