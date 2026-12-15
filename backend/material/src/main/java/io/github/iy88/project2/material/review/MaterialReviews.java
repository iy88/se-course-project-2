package io.github.iy88.project2.material.review;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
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
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Material review decisions and publication. Approval moves the version to
 * APPROVED_PENDING_PUBLICATION; only a verified index receipt activates it.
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
    private final ObjectProvider<PublicationPort> publications;
    private final MaterialObjectRepository objects;
    private final MaterialTasks tasks;

    public MaterialReviews(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialExtractionRepository extractions, MaterialVersions materialVersions,
            MaterialChangeLogRepository changes, ObjectProvider<PublicationPort> publications,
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
        MaterialVersionEntity stub = versions.require(versionId, false);
        MaterialEntity material = materials.require(stub.materialId(), true);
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
        if (stored == MaterialReviewDecision.APPROVED) {
            requireReadyExtraction(version);
        }
        reviews.persist(new MaterialReviewEntity(UUID.randomUUID(), versionId, stored, reason, visibleReasonSummary,
                reviewerId, reviewerRole, now));
        if (stored == MaterialReviewDecision.APPROVED) {
            version.approve();
            registerPublication(material, version);
        } else {
            version.reject();
        }
        return materialVersions.management(reviewerId, true, material.id());
    }

    private void requireReadyExtraction(MaterialVersionEntity version) {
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
    }

    private void registerPublication(MaterialEntity material, MaterialVersionEntity version) {
        PublicationPort port = publications.getIfAvailable();
        if (port == null) {
            throw MaterialFailure.unavailable("Publication indexing is temporarily unavailable.");
        }
        long publicationEpoch = material.sourceRevision() + 1;
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                publicationEpoch, version.fileSetFingerprint());
        port.register(new PublicationPort.Intent(candidate, null, material.sourceRevision(),
                version.fileSetFingerprint()));
    }

    @Transactional
    public MaterialViews.PublicationRetry requestRetry(UUID versionId, String idempotencyKey, Instant now) {
        MaterialVersionEntity version = versions.require(versionId, false);
        MaterialEntity material = materials.require(version.materialId(), false);
        if (version.status() != MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
            throw MaterialFailure.conflict("PUBLICATION_NOT_RETRYABLE",
                    "Only a failed pending publication can be retried.");
        }
        PublicationPort port = publications.getIfAvailable();
        if (port == null) {
            throw MaterialFailure.unavailable("Publication indexing is temporarily unavailable.");
        }
        long publicationEpoch = material.sourceRevision() + 1;
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                publicationEpoch, version.fileSetFingerprint());
        PublicationPort.ExecutionKey key = port.requestRetry(candidate,
                idempotencyKey == null ? UUID.randomUUID().toString() : idempotencyKey);
        return new MaterialViews.PublicationRetry(version.id(), publicationEpoch, key.attempt());
    }

    /**
     * Applies the verified index receipt. The search slice calls this after its verification commits;
     * a superseded or non-current candidate never switches the material pointer.
     */
    /**
     * Applies the verified index receipt for the actual current attempt. The checked execution is
     * locked through the shared publication port so a competing attempt cannot advance while this
     * transaction checks the business candidate; anything other than a verified receipt leaves the
     * material pointer unchanged.
     */
    @Transactional
    public boolean applyVerifiedReceipt(UUID versionId, long attempt, Instant now) {
        MaterialVersionEntity stub = versions.require(versionId, false);
        MaterialEntity material = materials.require(stub.materialId(), true);
        MaterialVersionEntity version = versions.require(versionId, true);
        if (version.status() != MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
            return false;
        }
        PublicationPort port = publications.getIfAvailable();
        if (port == null) {
            throw MaterialFailure.unavailable("Publication indexing is temporarily unavailable.");
        }
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                material.sourceRevision() + 1, version.fileSetFingerprint());
        var execution = new PublicationPort.ExecutionKey(candidate, attempt);
        PublicationPort.Receipt receipt = port.lockCurrentReceipt(execution).orElse(null);
        if (receipt == null || !execution.equals(receipt.execution())
                || receipt.outcome() != PublicationPort.Outcome.VERIFIED || receipt.verification() == null) {
            return false;
        }
        if (!eligibleForActivation(version)) {
            port.retire(new PublicationPort.RetiredScope(candidate, receipt.verification().indexScope()));
            return false;
        }
        MaterialVersionEntity current = versions.available(material.id(), true).orElse(null);
        if (current != null && !current.id().equals(version.id())) {
            cleanupOldVersion(current, now);
            current.supersede();
        }
        version.activate(now);
        material.advanceSourceRevision();
        return true;
    }

    private boolean eligibleForActivation(MaterialVersionEntity version) {
        MaterialFileEntity file = files.active(version.id(), false).orElse(null);
        if (file == null || file.uploadState() != MaterialUploadState.CONFIRMED
                || version.fileSetFingerprint() == null
                || !version.fileSetFingerprint().equals(io.github.iy88.project2.material.extraction.MaterialExtractions
                        .fingerprint(file))) {
            return false;
        }
        MaterialExtractionEntity extraction = extractions.latest(version.id()).orElse(null);
        return extraction != null && extraction.status() == MaterialExtractionState.READY
                && extraction.sourceFileSetFingerprint().equals(version.fileSetFingerprint());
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
