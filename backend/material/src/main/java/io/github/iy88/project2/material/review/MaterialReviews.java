package io.github.iy88.project2.material.review;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialReviewDecision;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Material review decisions and publication. Approval moves the version to
 * APPROVED_PENDING_PUBLICATION and writes the canonical index task into the caller's transaction;
 * only a verified index receipt activates it.
 */
@Service
public class MaterialReviews {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialReviewRepository reviews;
    private final MaterialExtractionRepository extractions;
    private final MaterialVersions materialVersions;
    private final MaterialChangeLogRepository changes;
    private final PublicationPort publications;
    private final MaterialObjectRepository objects;
    private final MaterialTasks tasks;

    public MaterialReviews(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialExtractionRepository extractions, MaterialVersions materialVersions,
            MaterialChangeLogRepository changes, PublicationPort publications,
            MaterialObjectRepository objects, MaterialTasks tasks) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.reviews = reviews;
        this.extractions = extractions;
        this.materialVersions = materialVersions;
        this.changes = changes;
        this.publications = publications;
        this.objects = objects;
        this.tasks = tasks;
    }

    @Transactional
    public MaterialViews.Management decide(UUID reviewerId, String reviewerRole, UUID versionId, String decision,
            String reason, String visibleReasonSummary, Instant now) {
        // Read only the foreign key first so material and version locks load fresh managed state.
        UUID materialId = versions.materialIdOf(versionId);
        MaterialEntity material = materials.require(materialId, true);
        MaterialVersionEntity version = versions.require(versionId, true);
        MaterialReviewEntity existing = reviews.byVersion(versionId).orElse(null);
        if (existing != null) {
            boolean same = existing.decision() == toStored(decision);
            if (!same) {
                throw MaterialFailure.conflict("REVIEW_ALREADY_DECIDED", "The version was already reviewed.");
            }
            return materialVersions.management(reviewerId, true, material.id());
        }
        if (version.status() != MaterialVersionStatus.PENDING_REVIEW) {
            throw MaterialFailure.conflict("VERSION_NOT_PENDING", "The version is not awaiting review.");
        }
        MaterialReviewDecision stored = toStored(decision);
        if (stored == MaterialReviewDecision.REJECTED && (reason == null || reason.isBlank())) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "A rejection reason is required.");
        }
        String digest = stored == MaterialReviewDecision.APPROVED ? requireReadyExtraction(version) : null;
        reviews.persist(new MaterialReviewEntity(UUID.randomUUID(), versionId, stored, reason, visibleReasonSummary,
                reviewerId, reviewerRole, now));
        if (stored == MaterialReviewDecision.APPROVED) {
            version.approve(digest);
            enqueueIndexWrite(material, version, now);
        } else {
            version.reject();
        }
        return materialVersions.management(reviewerId, true, material.id());
    }

    private String requireReadyExtraction(MaterialVersionEntity version) {
        MaterialFileEntity file = files.active(version.id(), false)
                .orElseThrow(() -> MaterialFailure.conflict("EXTRACTION_NOT_READY", "The file is not ready."));
        if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "The file is not confirmed.");
        }
        MaterialExtractionEntity extraction = extractions.latest(version.id()).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.READY
                || !extraction.sourceFileSetFingerprint().equals(version.fileSetFingerprint())) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY",
                    "Extraction must finish for the submitted file before approval.");
        }
        return extraction.contentHash();
    }

    private void enqueueIndexWrite(MaterialEntity material, MaterialVersionEntity version, Instant now) {
        String fingerprint = version.fileSetFingerprint();
        if (fingerprint == null || fingerprint.isBlank()) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "The frozen file set fingerprint is missing.");
        }
        long sourceRevision = material.sourceRevision();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                sourceRevision + 1, version.indexInputDigest());
        tasks.indexWrite(new PublicationPort.Intent(candidate, null, sourceRevision, fingerprint), now);
    }

    @Transactional
    public MaterialViews.PublicationRetry requestRetry(UUID versionId, String idempotencyKey, Instant now) {
        UUID materialId = versions.materialIdOf(versionId);
        MaterialEntity material = materials.require(materialId, true);
        MaterialVersionEntity version = versions.require(versionId, true);
        requireRetryableStatus(version);
        requireFingerprint(version);
        if (!eligibleForActivation(version)) {
            throw MaterialFailure.conflict("CANDIDATE_INVALIDATED",
                    "The candidate failed a business check and requires resubmission.");
        }
        long publicationEpoch = material.sourceRevision() + 1;
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                publicationEpoch, version.indexInputDigest());
        PublicationPort.ExecutionKey key = publications.requestRetry(candidate,
                idempotencyKey == null || idempotencyKey.isBlank()
                        ? UUID.randomUUID().toString() : idempotencyKey);
        if (key == null || !candidate.equals(key.candidate()) || key.attempt() < 1) {
            throw MaterialFailure.conflict("CANDIDATE_SUPERSEDED",
                    "The publication retry no longer matches the candidate.");
        }
        version.retryPublication();
        return new MaterialViews.PublicationRetry(version.id(), publicationEpoch, key.attempt());
    }

    private static void requireRetryableStatus(MaterialVersionEntity version) {
        if (version.status() == MaterialVersionStatus.PUBLICATION_INVALIDATED) {
            throw MaterialFailure.conflict("CANDIDATE_INVALIDATED",
                    "The candidate failed a business check and requires resubmission.");
        }
        if (version.status() == MaterialVersionStatus.SUPERSEDED) {
            throw MaterialFailure.conflict("CANDIDATE_SUPERSEDED", "The candidate is superseded.");
        }
        if (version.status() != MaterialVersionStatus.PUBLICATION_FAILED) {
            throw MaterialFailure.conflict("PUBLICATION_NOT_RETRYABLE",
                    "Only a failed pending publication can be retried.");
        }
    }

    private static void requireFingerprint(MaterialVersionEntity version) {
        String fingerprint = version.fileSetFingerprint();
        if (fingerprint == null || fingerprint.isBlank()) {
            throw MaterialFailure.conflict("CANDIDATE_INVALIDATED",
                    "The candidate failed a business check and requires resubmission.");
        }
    }

    /** Lists pending approved candidates without preloading managed entities into the sweep transactions. */
    @Transactional(readOnly = true)
    public List<UUID> pendingApprovedVersionIds() {
        return versions.pendingApprovedVersionIds();
    }

    /**
     * Completes the staged approval chain for seeds that run while extraction is still pending.
     * The candidate identity is frozen from the real extraction result before the index task exists.
     */
    @Transactional
    public void queueIndexIfReady(UUID versionId, Instant now) {
        UUID materialId = versions.materialIdOf(versionId);
        MaterialEntity material = materials.require(materialId, true);
        MaterialVersionEntity version = versions.require(versionId, true);
        if (version.status() != MaterialVersionStatus.APPROVED_PENDING_PUBLICATION
                || !version.awaitingIndexInput()) {
            return;
        }
        MaterialFileEntity file = files.active(version.id(), false).orElse(null);
        if (file == null || file.uploadState() != MaterialUploadState.CONFIRMED
                || version.fileSetFingerprint() == null
                || !version.fileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return;
        }
        MaterialExtractionEntity extraction = extractions.latest(version.id()).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.READY
                || !version.fileSetFingerprint().equals(extraction.sourceFileSetFingerprint())) {
            return;
        }
        version.freezeIndexInput(extraction.contentHash());
        enqueueIndexWrite(material, version, now);
    }

    /** Applies the receipt for the expected current attempt; stale or mismatched receipts are ignored. */
    @Transactional
    public boolean applyVerifiedReceipt(UUID versionId, long attempt, Instant now) {
        if (attempt < 1) {
            return false;
        }
        return applyReceipt(versionId, null, attempt, now);
    }

    /** Recovery sweep entry point; applies only the actual latest receipt and never a stale attempt. */
    @Transactional
    public boolean recoverVerifiedReceipt(UUID versionId, Instant now) {
        return applyReceipt(versionId, null, null, now);
    }

    /** Receipt wake entry point; runs in its own transaction so it never joins the publisher transaction. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean applyLatestReceipt(PublicationPort.Candidate candidate, Instant now) {
        if (candidate == null || candidate.kind() != PublicationPort.Kind.MATERIAL
                || candidate.subjectId() == null || candidate.candidateId() == null) {
            return false;
        }
        try {
            return applyReceipt(candidate.candidateId(), candidate, null, now);
        } catch (MaterialFailure failure) {
            if (failure.statusCode() != 404) {
                throw failure;
            }
            return false;
        }
    }

    private boolean applyReceipt(UUID versionId, PublicationPort.Candidate expectedCandidate,
            Long expectedAttempt, Instant now) {
        UUID materialId = versions.materialIdOf(versionId);
        MaterialEntity material = materials.require(materialId, true);
        MaterialVersionEntity version = versions.require(versionId, true);
        if (!pendingApproval(material, version) || version.awaitingIndexInput()) {
            return false;
        }
        requireFingerprint(version);
        long publicationEpoch = material.sourceRevision() + 1;
        if (expectedCandidate != null
                && (!expectedCandidate.subjectId().equals(material.id())
                        || expectedCandidate.publicationEpoch() != publicationEpoch
                        || !version.indexInputDigest().equals(expectedCandidate.inputDigest()))) {
            return false;
        }
        var candidate = expectedCandidate != null ? expectedCandidate
                : new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                        publicationEpoch, version.indexInputDigest());
        PublicationPort.Receipt receipt = expectedAttempt == null
                ? publications.lockLatestReceipt(candidate).orElse(null)
                : publications.lockCurrentReceipt(new PublicationPort.ExecutionKey(candidate, expectedAttempt))
                        .orElse(null);
        return applyReceipt(material, version, candidate, receipt, expectedAttempt, publications, now);
    }

    private boolean applyReceipt(MaterialEntity material, MaterialVersionEntity version,
            PublicationPort.Candidate candidate, PublicationPort.Receipt receipt, Long expectedAttempt,
            PublicationPort port, Instant now) {
        if (receipt == null || receipt.execution() == null || receipt.outcome() == null
                || !containsCandidate(receipt, candidate)) {
            return false;
        }
        long attempt = receipt.execution().attempt();
        if (attempt < 1 || expectedAttempt != null && attempt != expectedAttempt) {
            return false;
        }
        return switch (receipt.outcome()) {
            case VERIFIED -> applyVerified(material, version, candidate, receipt, port, now);
            case RETRIES_EXHAUSTED -> {
                version.publicationFailed();
                yield true;
            }
            case SUPERSEDED -> {
                version.publicationInvalidated();
                yield true;
            }
            case RETRYABLE_FAILURE -> false;
        };
    }

    private boolean applyVerified(MaterialEntity material, MaterialVersionEntity version,
            PublicationPort.Candidate candidate, PublicationPort.Receipt receipt, PublicationPort port,
            Instant now) {
        if (!verifiedReceipt(receipt, candidate)) {
            return false;
        }
        if (!eligibleForActivation(version)) {
            version.publicationInvalidated();
            enqueueIndexCleanup(candidate, receipt, now);
            return true;
        }
        activate(material, version, port, now);
        return true;
    }

    private void activate(MaterialEntity material, MaterialVersionEntity version, PublicationPort port,
            Instant now) {
        MaterialVersionEntity current = versions.available(material.id(), true).orElse(null);
        if (current != null && !current.id().equals(version.id())) {
            retirePublishedVersion(material, current, material.sourceRevision(), port, now);
            cleanupOldVersion(current, now);
            current.supersede();
            // V20 allows one AVAILABLE version per material; flush the old state before activation.
            versions.flush();
        }
        version.activate(now);
        material.advanceSourceRevision();
        port.visibilityChanged();
    }

    private static boolean pendingApproval(MaterialEntity material, MaterialVersionEntity version) {
        return version.materialId().equals(material.id())
                && version.status() == MaterialVersionStatus.APPROVED_PENDING_PUBLICATION;
    }

    private static boolean verifiedReceipt(PublicationPort.Receipt receipt, PublicationPort.Candidate candidate) {
        return containsCandidate(receipt, candidate)
                && receipt.outcome() == PublicationPort.Outcome.VERIFIED
                && receipt.verification() != null
                && receipt.verification().indexScope() != null
                && !receipt.verification().indexScope().isBlank();
    }

    private static boolean containsCandidate(PublicationPort.Receipt receipt,
            PublicationPort.Candidate candidate) {
        return receipt.execution() != null && candidate.equals(receipt.execution().candidate());
    }

    private boolean eligibleForActivation(MaterialVersionEntity version) {
        MaterialFileEntity file = files.active(version.id(), false).orElse(null);
        if (file == null || file.uploadState() != MaterialUploadState.CONFIRMED
                || version.fileSetFingerprint() == null
                || !version.fileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return false;
        }
        MaterialExtractionEntity extraction = extractions.latest(version.id()).orElse(null);
        return extraction != null && extraction.status() == MaterialExtractionState.READY
                && extraction.sourceFileSetFingerprint().equals(version.fileSetFingerprint())
                && version.indexInputDigest().equals(extraction.contentHash());
    }

    private void retirePublishedVersion(MaterialEntity material, MaterialVersionEntity publishedVersion,
            long publishedEpoch, PublicationPort port, Instant now) {
        if (publishedVersion.status() != MaterialVersionStatus.AVAILABLE) {
            return;
        }
        requireFingerprint(publishedVersion);
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(),
                publishedVersion.id(), publishedEpoch, publishedVersion.indexInputDigest());
        port.lockLatestReceipt(candidate).ifPresent(receipt -> enqueueIndexCleanup(candidate, receipt, now));
    }

    private void enqueueIndexCleanup(PublicationPort.Candidate candidate, PublicationPort.Receipt receipt,
            Instant now) {
        if (receipt == null || !containsCandidate(receipt, candidate)
                || receipt.outcome() != PublicationPort.Outcome.VERIFIED || receipt.verification() == null) {
            return;
        }
        String scope = receipt.verification().indexScope();
        if (scope == null || scope.isBlank()) {
            return;
        }
        tasks.indexCleanup(new PublicationPort.RetiredScope(candidate, scope), now);
    }

    private void cleanupOldVersion(MaterialVersionEntity version, Instant now) {
        files.active(version.id(), true).ifPresent(file -> {
            if (file.objectId() == null) {
                return;
            }
            objects.find(file.objectId(), true).ifPresent(object -> cleanup(object, now));
        });
    }

    private void cleanup(MaterialObjectEntity object, Instant now) {
        object.cleanupPending();
        tasks.cleanup(object.id(), object.objectKey(), now);
    }

    private static MaterialReviewDecision toStored(String decision) {
        if ("APPROVE".equals(decision)) {
            return MaterialReviewDecision.APPROVED;
        }
        if ("REJECT".equals(decision)) {
            return MaterialReviewDecision.REJECTED;
        }
        throw new MaterialFailure(400, "INVALID_REQUEST", "Unknown review decision.");
    }
}
