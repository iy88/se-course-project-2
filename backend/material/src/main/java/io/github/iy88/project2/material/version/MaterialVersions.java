package io.github.iy88.project2.material.version;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialReviewDecision;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionEntity;
import io.github.iy88.project2.material.review.MaterialFeedbackRevisionRepository;
import io.github.iy88.project2.material.review.MaterialReviewEntity;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownEntity;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.upload.MaterialFileRequest;
import io.github.iy88.project2.material.upload.MaterialUploads;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Material and version lifecycle: authoring, submission, withdrawal and management projection. */
@Service
public class MaterialVersions {
    private final int maxNameChars;
    private final int maxNoteChars;
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialReviewRepository reviews;
    private final MaterialFeedbackRevisionRepository feedbackRevisions;
    private final MaterialTakedownRepository takedowns;
    private final MaterialCreateRequestRepository createRequests;
    private final MaterialUploads uploads;
    private final MaterialExtractions extractions;
    private final MaterialAccounts accounts;
    private final FeedbackPorts.FeedbackScope feedbackScope;

    public MaterialVersions(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialFeedbackRevisionRepository feedbackRevisions, MaterialTakedownRepository takedowns,
            MaterialCreateRequestRepository createRequests, MaterialUploads uploads, MaterialExtractions extractions,
            MaterialAccounts accounts, FeedbackPorts.FeedbackScope feedbackScope,
            @Value("${MATERIAL_NAME_MAX_CHARS:200}") int maxNameChars,
            @Value("${MATERIAL_VERSION_NOTE_MAX_CHARS:500}") int maxNoteChars) {
        if (maxNameChars < 1 || maxNoteChars < 1) {
            throw new IllegalArgumentException("Material text limits must be positive.");
        }
        this.maxNameChars = maxNameChars;
        this.maxNoteChars = maxNoteChars;
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.reviews = reviews;
        this.feedbackRevisions = feedbackRevisions;
        this.takedowns = takedowns;
        this.createRequests = createRequests;
        this.uploads = uploads;
        this.extractions = extractions;
        this.accounts = accounts;
        this.feedbackScope = feedbackScope;
    }

    @Transactional
    public MaterialViews.Created create(UUID actorId, boolean admin, String name, String versionNote,
            MaterialFileRequest file, UUID requestId, Instant now) {
        String resolvedName = name == null ? "" : name.trim();
        if (resolvedName.isEmpty() || resolvedName.codePointCount(0, resolvedName.length()) > maxNameChars) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "A material name is required.");
        }
        validateNote(versionNote);
        String digest = MaterialExtractions.sha256(resolvedName + "|" + (versionNote == null ? "" : versionNote)
                + "|" + file.fileName() + "|" + file.mediaType() + "|" + file.sizeBytes() + "|"
                + file.checksumAlgorithm() + "|" + file.checksum());
        if (requestId != null) {
            var existing = createRequests.find(actorId, requestId);
            if (existing.isPresent()) {
                if (!digest.equals(existing.get().requestDigest())) {
                    throw MaterialFailure.conflict("IDEMPOTENCY_CONFLICT",
                            "The idempotency key was already used for a different request.");
                }
                return replay(actorId, existing.get(), now);
            }
        }
        var material = new MaterialEntity(UUID.randomUUID(), resolvedName, actorId, now);
        materials.persist(material);
        var version = new MaterialVersionEntity(UUID.randomUUID(), material.id(), 1,
                versionNote == null ? "" : versionNote, actorId, now);
        versions.persist(version);
        MaterialUploads.Issued issued = uploads.issueForVersion(version, file,
                requestId == null ? UUID.randomUUID() : requestId, actorId, now);
        if (requestId != null) {
            createRequests.persist(new MaterialCreateRequestEntity(actorId, requestId, digest, material.id(),
                    version.id(), now));
        }
        return new MaterialViews.Created(material.id(), version.id(), issued.ticket());
    }

    private MaterialViews.Created replay(UUID actorId, MaterialCreateRequestEntity request, Instant now) {
        MaterialFileEntity file = files.active(request.versionId(), false).orElseThrow(() ->
                MaterialFailure.conflict("FILE_ALREADY_EXISTS", "The replayed material has no uploadable file."));
        MaterialUploads.Issued issued = uploads.reissue(file.id(), actorId, now);
        return new MaterialViews.Created(request.materialId(), request.versionId(), issued.ticket());
    }

    private void validateNote(String note) {
        if (note != null && note.codePointCount(0, note.length()) > maxNoteChars) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "The version note is too long.");
        }
    }

    @Transactional
    public MaterialViews.VersionCreated newVersion(UUID actorId, boolean admin, UUID materialId, String versionNote,
            MaterialFileRequest file, Instant now) {
        MaterialEntity material = requireManage(materialId, actorId, admin);
        validateNote(versionNote);
        if (versions.editing(materialId).isPresent()) {
            throw MaterialFailure.conflict("CANDIDATE_ALREADY_EXISTS",
                    "An editable candidate already exists for this material.");
        }
        var version = new MaterialVersionEntity(UUID.randomUUID(), material.id(), versions.nextVersionNo(materialId),
                versionNote == null ? "" : versionNote, actorId, now);
        versions.persist(version);
        MaterialUploads.Issued issued = uploads.issueForVersion(version, file, UUID.randomUUID(), actorId, now);
        MaterialViews.Version view = versionView(version);
        return new MaterialViews.VersionCreated(view.versionId(), view.materialId(), view.versionNo(), view.status(),
                view.versionNote(), view.fileSetFingerprint(), view.file(), view.canSubmit(), view.submitBlockers(),
                issued.ticket());
    }

    @Transactional
    public MaterialViews.UploadTicket issueFile(UUID actorId, boolean admin, UUID versionId,
            MaterialFileRequest file, UUID replaceFileId, Instant now) {
        MaterialVersionEntity version = versions.require(versionId, false);
        requireManage(version.materialId(), actorId, admin);
        MaterialUploads.Issued issued;
        if (replaceFileId == null) {
            issued = uploads.issueForVersion(version, file, UUID.randomUUID(), actorId, now);
        } else {
            MaterialViewFile existing = activeFile(versionId);
            if (existing == null) {
                issued = uploads.issueForVersion(version, file, UUID.randomUUID(), actorId, now);
            } else {
                issued = uploads.replace(version, file, replaceFileId, actorId, now);
            }
        }
        return issued.ticket();
    }

    @Transactional
    public MaterialViews.Version submit(UUID actorId, boolean admin, UUID versionId, UUID feedbackId, Instant now) {
        UUID materialId = versions.materialIdOf(versionId);
        MaterialEntity material = requireManageLocked(materialId, actorId, admin);
        MaterialVersionEntity version = versions.require(versionId, true);
        if (version.status() == MaterialVersionStatus.PENDING_REVIEW) {
            requireNotReservedByJointReview(version);
            return replaySubmission(version, feedbackId);
        }
        if (!version.status().editable()) {
            throw MaterialFailure.conflict("VERSION_FROZEN", "The version can no longer be submitted.");
        }
        var candidate = versions.candidate(version.materialId(), false);
        if (candidate.isPresent()) {
            requireNotReservedByJointReview(candidate.get());
            throw MaterialFailure.conflict("CANDIDATE_ALREADY_SUBMITTED",
                    "The material already has a candidate under review.");
        }
        MaterialFileEntity file = requireSubmittableFile(versionId);
        if (feedbackId != null) {
            bindFeedback(feedbackId, material.id(), versionId);
        }
        String fingerprint = MaterialExtractions.fingerprint(file);
        ensureExtraction(version, file, fingerprint, now);
        version.submit(fingerprint, now);
        return versionView(version);
    }

    private MaterialViews.Version replaySubmission(MaterialVersionEntity version, UUID feedbackId) {
        var existing = feedbackRevisions.byCandidate(version.id()).orElse(null);
        boolean sameBinding = feedbackId == null
                ? existing == null
                : existing != null && existing.feedbackId().equals(feedbackId);
        if (!sameBinding) {
            throw MaterialFailure.conflict("FEEDBACK_BINDING_CONFLICT",
                    "The version was submitted with a different feedback binding.");
        }
        return versionView(version);
    }

    private MaterialFileEntity requireSubmittableFile(UUID versionId) {
        MaterialFileEntity file = files.active(versionId, true)
                .orElseThrow(() -> MaterialFailure.conflict("NO_FILE", "The version has no file."));
        if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "Confirm the uploaded file first.");
        }
        return file;
    }

    private void bindFeedback(UUID feedbackId, UUID materialId, UUID versionId) {
        if (!feedbackScope.allowsMaterial(feedbackId, materialId)) {
            throw MaterialFailure.unprocessable("FEEDBACK_MATERIAL_NOT_ASSOCIATED",
                    "The feedback does not cover this material.");
        }
        var existing = feedbackRevisions.byCandidate(versionId).orElse(null);
        if (existing != null && !existing.feedbackId().equals(feedbackId)) {
            throw MaterialFailure.conflict("FEEDBACK_BINDING_CONFLICT",
                    "The version is already bound to another feedback.");
        }
        if (existing == null) {
            feedbackRevisions.persist(new MaterialFeedbackRevisionEntity(versionId, feedbackId, materialId,
                    feedbackRevisions.nextSubmissionOrder(feedbackId, materialId)));
        }
    }

    private void ensureExtraction(MaterialVersionEntity version, MaterialFileEntity file, String fingerprint,
            Instant now) {
        var latest = extractions.latest(version.id());
        if (latest == null || !latest.sourceFileSetFingerprint().equals(fingerprint)) {
            extractions.schedule(version, file, fingerprint, now);
        }
    }

    @Transactional
    public MaterialViews.Version withdraw(UUID actorId, boolean admin, UUID versionId, String reason, Instant now) {
        UUID materialId = versions.materialIdOf(versionId);
        requireManageLocked(materialId, actorId, admin);
        MaterialVersionEntity version = versions.require(versionId, true);
        if (version.status() == MaterialVersionStatus.WITHDRAWN) {
            return versionView(version);
        }
        requireNotReservedByJointReview(version);
        if (!version.status().candidate()) {
            throw MaterialFailure.conflict("REVIEW_ALREADY_DECIDED", "The version has already been decided.");
        }
        version.withdraw(reason, now);
        return versionView(version);
    }

    @Transactional(readOnly = true)
    public MaterialViews.Management management(UUID actorId, boolean admin, UUID materialId) {
        MaterialEntity material = requireManage(materialId, actorId, admin);
        List<MaterialViews.ManagementVersion> versionViews = new ArrayList<>();
        for (MaterialVersionEntity version : versions.byMaterial(materialId)) {
            versionViews.add(managementVersion(version));
        }
        UUID activeVersionId = versions.available(materialId, false).map(MaterialVersionEntity::id).orElse(null);
        MaterialTakedownEntity open = takedowns.open(materialId).orElse(null);
        MaterialViews.OpenTakedown openView = open == null ? null
                : new MaterialViews.OpenTakedown(open.id(), open.status(), open.createdAt(), open.targetVersionId());
        return new MaterialViews.Management(material.id(), material.name(),
                accounts.summary(material.currentMaintainerId()), material.restrictNewBinding(), activeVersionId,
                versionViews, openView);
    }

    @Transactional(readOnly = true)
    public MaterialViews.Version view(UUID actorId, boolean admin, UUID versionId) {
        MaterialVersionEntity version = versions.require(versionId, false);
        requireManage(version.materialId(), actorId, admin);
        return versionView(version);
    }

    /** Managed preview: exact version and file, never an access fact. */
    @Transactional(readOnly = true)
    public String preview(UUID actorId, boolean admin, UUID versionId, UUID fileId, Instant now) {
        MaterialVersionEntity version = versions.require(versionId, false);
        requireManage(version.materialId(), actorId, admin);
        return uploads.previewUrl(versionId, fileId, now);
    }

    public MaterialEntity requireManage(UUID materialId, UUID actorId, boolean admin) {
        MaterialEntity material = materials.require(materialId, false);
        requireManagingActor(material, actorId, admin);
        return material;
    }

    private MaterialEntity requireManageLocked(UUID materialId, UUID actorId, boolean admin) {
        MaterialEntity material = materials.require(materialId, true);
        requireManagingActor(material, actorId, admin);
        return material;
    }

    private static void requireManagingActor(MaterialEntity material, UUID actorId, boolean admin) {
        if (!admin && !material.currentMaintainerId().equals(actorId)) {
            throw MaterialFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
    }

    public static void requireNotReservedByJointReview(MaterialVersionEntity version) {
        if (version.jointReviewRequestId() != null && (version.status() == MaterialVersionStatus.PENDING_REVIEW
                || version.status() == MaterialVersionStatus.APPROVED_PENDING_PUBLICATION
                || version.status() == MaterialVersionStatus.PUBLICATION_FAILED)) {
            throw MaterialFailure.conflict("CANDIDATE_RESERVED_BY_JOINT_REVIEW",
                    "The material candidate is reserved by a joint course review.");
        }
    }

    private MaterialViews.ManagementVersion managementVersion(MaterialVersionEntity version) {
        MaterialReviewEntity review = reviews.byVersion(version.id()).orElse(null);
        MaterialViews.Review reviewView = review == null ? null : new MaterialViews.Review(
                review.decision() == MaterialReviewDecision.APPROVED ? "APPROVE" : "REJECT", review.reason(),
                accounts.summary(review.reviewerId()), review.decidedAt());
        return new MaterialViews.ManagementVersion(version.id(), version.versionNo(), version.status(),
                version.versionNote(), version.submittedAt(), version.effectiveAt(), version.fileSetFingerprint(),
                reviewView, fileView(version.id()));
    }

    public MaterialViews.Version versionView(MaterialVersionEntity version) {
        MaterialViews.File file = fileView(version.id());
        boolean canSubmit = version.status().editable() && file != null
                && file.uploadState() == MaterialUploadState.CONFIRMED;
        List<MaterialViews.SubmitBlocker> blockers = new ArrayList<>();
        if (file == null) {
            blockers.add(new MaterialViews.SubmitBlocker("NO_FILE", null));
        } else if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            blockers.add(new MaterialViews.SubmitBlocker("FILE_NOT_CONFIRMED", file.fileId()));
        }
        if (version.status().candidate()) {
            blockers.add(new MaterialViews.SubmitBlocker("CANDIDATE_ALREADY_SUBMITTED", null));
        }
        if (!version.status().editable() && !version.status().candidate()) {
            blockers.add(new MaterialViews.SubmitBlocker("VERSION_FROZEN", null));
        }
        return new MaterialViews.Version(version.id(), version.materialId(), version.versionNo(), version.status(),
                version.versionNote(), version.fileSetFingerprint(), file, canSubmit, List.copyOf(blockers));
    }

    public MaterialViews.File fileView(UUID versionId) {
        return files.active(versionId, false).map(file -> new MaterialViews.File(file.id(), file.fileName(),
                file.mediaType(), file.sizeBytes(), file.uploadState(), file.extractionState())).orElse(null);
    }

    private MaterialViewFile activeFile(UUID versionId) {
        return files.active(versionId, false)
                .map(file -> new MaterialViewFile(file.id(), file.uploadState())).orElse(null);
    }

    private record MaterialViewFile(UUID id, MaterialUploadState uploadState) { }

    /** Resolves the frozen extraction snapshot used by the search slice. */
    @Transactional(readOnly = true)
    public MaterialViews.Extraction extraction(UUID actorId, boolean admin, UUID materialId, UUID versionId) {
        MaterialVersionEntity version = versions.require(versionId, false);
        if (!version.materialId().equals(materialId)) {
            throw MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND", "Material version not found.");
        }
        requireManage(version.materialId(), actorId, admin);
        return extractions.view(versionId);
    }

    @Transactional(readOnly = true)
    public MaterialViews.Extraction extractionFor(UUID versionId) {
        return extractions.view(versionId);
    }

    /** Retrying extraction requires the same authority as editing the version. */
    @Transactional
    public MaterialExtractionEntity retryExtraction(UUID actorId, boolean admin, UUID versionId, UUID fileId,
            Instant now) {
        MaterialVersionEntity version = versions.require(versionId, false);
        requireManage(version.materialId(), actorId, admin);
        return extractions.retry(versionId, fileId, now);
    }

    public static boolean eligibleForReview(MaterialVersionEntity version) {
        return version.status() == MaterialVersionStatus.PENDING_REVIEW;
    }

    public static boolean extractionReady(MaterialViews.File file) {
        return file != null && file.extractionState() == MaterialExtractionState.READY;
    }

    /** Course draft picker is only exposed to verified draft editors. */
    @Transactional(readOnly = true)
    public void requireDraft(UUID actorId, boolean admin, CoursePorts.DraftAccessContext draft, CoursePorts ports) {
        ports.requireDraftAccess(new CoursePorts.Subject(actorId), draft);
    }
}
