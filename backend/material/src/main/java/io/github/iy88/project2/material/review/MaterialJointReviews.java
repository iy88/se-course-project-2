package io.github.iy88.project2.material.review;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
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
import io.github.iy88.project2.material.upload.MaterialFileRequest;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Material side of the Q-05 joint course review. The course slice calls these operations through
 * {@link MaterialPorts}; locks follow the shared order material rows by id, then version rows by id.
 */
@Service
public class MaterialJointReviews {
    private static final Set<MaterialVersionStatus> TARGET_STATUSES = Set.of(
            MaterialVersionStatus.EDITING, MaterialVersionStatus.PENDING_REVIEW,
            MaterialVersionStatus.APPROVED_PENDING_PUBLICATION, MaterialVersionStatus.PUBLICATION_FAILED);

    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialReviewRepository reviews;
    private final MaterialExtractionRepository extractions;
    private final MaterialExtractions extractionTasks;
    private final MaterialObjectRepository objects;
    private final MaterialTasks tasks;
    private final PublicationPort publications;
    private final MaterialVersions materialVersions;

    public MaterialJointReviews(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialExtractionRepository extractions, MaterialExtractions extractionTasks,
            MaterialObjectRepository objects, MaterialTasks tasks, PublicationPort publications,
            MaterialVersions materialVersions) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.reviews = reviews;
        this.extractions = extractions;
        this.extractionTasks = extractionTasks;
        this.objects = objects;
        this.tasks = tasks;
        this.publications = publications;
        this.materialVersions = materialVersions;
    }

    @Transactional
    public MaterialPorts.CreatedForDraft createForDraft(UUID actorId, boolean admin, String name,
            String versionNote, MaterialPorts.FileInput input, UUID requestId, Instant now) {
        MaterialFileRequest file = new MaterialFileRequest(input.fileName(), input.mediaType(), input.sizeBytes(),
                input.checksumAlgorithm(), input.checksum());
        MaterialViews.Created created = materialVersions.create(actorId, admin, name, versionNote, file, requestId,
                now);
        MaterialViews.UploadTicket ticket = created.upload();
        return new MaterialPorts.CreatedForDraft(created.materialId(), created.versionId(), ticket.fileId(),
                ticket.uploadId(), ticket.fileName(), ticket.putUrl(), ticket.requiredHeaders(), ticket.expiresAt());
    }

    @Transactional(readOnly = true)
    public List<MaterialPorts.DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin,
            List<UUID> materialIds) {
        List<MaterialPorts.DraftMaterial> result = new ArrayList<>();
        for (UUID materialId : materialIds == null ? List.<UUID>of() : materialIds) {
            materials.find(materialId, false).ifPresent(material -> result.add(draftState(material, actorId, admin)));
        }
        return result;
    }

    @Transactional
    public MaterialPorts.FrozenJointMaterial freezeForJointReview(UUID actorId, boolean admin,
            UUID reviewRequestId, MaterialPorts.JointMaterialRef ref, Instant now) {
        MaterialEntity material = requireMaintainerLocked(ref.materialId(), actorId, admin);
        MaterialVersionEntity version = versions.find(ref.materialVersionId(), true)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND", "Material version not found."));
        requireReference(material, version, ref, false);
        if (version.status() != MaterialVersionStatus.EDITING) {
            throw MaterialFailure.conflict("MATERIAL_CANDIDATE_STATE_CHANGED", "Only an editable version can join a joint review.");
        }
        if (version.jointReviewRequestId() != null) {
            throw MaterialFailure.conflict("CANDIDATE_RESERVED_BY_JOINT_REVIEW", "The candidate is already reserved.");
        }
        var candidate = versions.candidate(material.id(), false);
        if (candidate.isPresent()) {
            MaterialVersions.requireNotReservedByJointReview(candidate.get());
            throw MaterialFailure.conflict("CANDIDATE_ALREADY_SUBMITTED", "The material already has a candidate under review.");
        }
        MaterialFileEntity file = activeFile(version.id(), ref.materialFileId());
        if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "Confirm the uploaded file first.");
        }
        String fingerprint = MaterialExtractions.fingerprint(file);
        ensureExtraction(version, file, fingerprint, now);
        version.submitForJoint(fingerprint, reviewRequestId, now);
        return new MaterialPorts.FrozenJointMaterial(material.id(), version.id(), file.id(), version.versionNo(),
                material.name(), file.fileName(), file.mediaType(), file.sizeBytes(),
                file.uploadState().name(), file.extractionState().name());
    }

    @Transactional(readOnly = true)
    public List<MaterialPorts.JointMaterialState> inspectJointMaterials(UUID reviewRequestId,
            List<MaterialPorts.JointMaterialRef> refs) {
        List<MaterialPorts.JointMaterialState> states = new ArrayList<>();
        for (MaterialPorts.JointMaterialRef ref : refs == null ? List.<MaterialPorts.JointMaterialRef>of() : refs) {
            MaterialEntity material = materials.find(ref.materialId(), false).orElse(null);
            MaterialVersionEntity version = versions.find(ref.materialVersionId(), false).orElse(null);
            if (material == null || version == null) {
                continue;
            }
            MaterialFileEntity file = files.find(ref.materialFileId(), false).orElse(null);
            states.add(state(material, version, file == null ? missingFile(ref) : file));
        }
        return states;
    }

    @Transactional
    public void approveJointMaterials(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            UUID reviewerId, String reviewerRole, Instant now) {
        requireAdmin(reviewerRole);
        LockedGroup group = lockGroup(reviewRequestId, refs, true);
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialEntity material = group.materials().get(ref.materialId());
            MaterialVersionEntity version = requireGroupCandidate(group, ref, reviewRequestId);
            if (version.status() != MaterialVersionStatus.PENDING_REVIEW) {
                throw MaterialFailure.conflict("VERSION_NOT_PENDING", "The version is not awaiting review.");
            }
            MaterialFileEntity file = activeFile(version.id(), ref.materialFileId());
            String digest = requireReadyExtraction(version, file);
            if (reviews.byVersion(version.id()).isPresent()) {
                throw MaterialFailure.conflict("REVIEW_ALREADY_DECIDED", "The version was already reviewed.");
            }
            reviews.persist(new MaterialReviewEntity(UUID.randomUUID(), version.id(),
                    MaterialReviewDecision.APPROVED, null, null, reviewerId, reviewerRole, now));
            version.approve(digest);
            enqueueIndexWrite(material, version, now);
        }
    }

    @Transactional
    public void rejectJointMaterials(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            UUID reviewerId, String reviewerRole, String reason, Instant now) {
        requireAdmin(reviewerRole);
        if (reason == null || reason.isBlank()) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "A rejection reason is required.");
        }
        LockedGroup group = lockGroup(reviewRequestId, refs, true);
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialVersionEntity version = requireGroupCandidate(group, ref, reviewRequestId);
            if (version.status() != MaterialVersionStatus.PENDING_REVIEW) {
                throw MaterialFailure.conflict("VERSION_NOT_PENDING", "The version is not awaiting review.");
            }
            if (reviews.byVersion(version.id()).isPresent()) {
                throw MaterialFailure.conflict("REVIEW_ALREADY_DECIDED", "The version was already reviewed.");
            }
            reviews.persist(new MaterialReviewEntity(UUID.randomUUID(), version.id(),
                    MaterialReviewDecision.REJECTED, reason, null, reviewerId, reviewerRole, now));
            version.reject();
            version.clearJointReview();
        }
    }

    @Transactional
    public void withdrawJointMaterials(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            String reason, Instant now) {
        LockedGroup group = lockGroup(reviewRequestId, refs, true);
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialVersionEntity version = requireGroupCandidate(group, ref, reviewRequestId);
            if (version.status() != MaterialVersionStatus.PENDING_REVIEW) {
                throw MaterialFailure.conflict("VERSION_NOT_PENDING", "The version is not awaiting review.");
            }
            version.withdraw(reason, now);
            version.clearJointReview();
        }
    }

    @Transactional
    public MaterialPorts.JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<MaterialPorts.JointMaterialRef> refs, Instant now) {
        return lockJointMaterialsForActivation(reviewRequestId, refs, List.of(), now);
    }

    /**
     * Locks all joint candidates and all bound activation target materials in the shared global
     * order. The version pass includes the joint target versions and the current available
     * versions of every bound material, including materials outside the joint review.
     */
    @Transactional
    public MaterialPorts.JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<MaterialPorts.JointMaterialRef> refs, List<MaterialPorts.ActivationTarget> activationTargets,
            Instant now) {
        LockedGroup group;
        try {
            group = lockGroup(reviewRequestId, refs, activationMaterialIds(activationTargets), false);
        } catch (MaterialFailure failure) {
            return new MaterialPorts.JointActivationCheck(MaterialPorts.JointActivationOutcome.INVALIDATED,
                    failure.code(), List.of());
        }
        List<MaterialPorts.JointMaterialState> states = new ArrayList<>();
        boolean retryable = false;
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialEntity material = group.materials().get(ref.materialId());
            MaterialVersionEntity version = group.versions().get(ref.materialVersionId());
            if (material == null || version == null || !version.materialId().equals(material.id())) {
                return new MaterialPorts.JointActivationCheck(MaterialPorts.JointActivationOutcome.INVALIDATED,
                        "MATERIAL_CANDIDATE_MISMATCH", states);
            }
            MaterialFileEntity file = files.find(ref.materialFileId(), false).orElse(null);
            states.add(state(material, version, file == null ? missingFile(ref) : file));
            String failure = validateActivationCandidate(material, version, ref, reviewRequestId);
            if (failure != null && !"MATERIAL_PUBLICATION_FAILED".equals(failure)) {
                return new MaterialPorts.JointActivationCheck(MaterialPorts.JointActivationOutcome.INVALIDATED,
                        failure, states);
            }
            retryable |= failure != null;
        }
        MaterialPorts.JointActivationOutcome outcome = retryable
                ? MaterialPorts.JointActivationOutcome.NOT_READY : MaterialPorts.JointActivationOutcome.READY;
        return new MaterialPorts.JointActivationCheck(outcome, retryable ? "MATERIAL_PUBLICATION_FAILED" : null,
                states);
    }

    @Transactional
    public String activateJointMaterials(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            Instant now) {
        LockedGroup group;
        try {
            group = lockGroup(reviewRequestId, refs, false);
        } catch (MaterialFailure failure) {
            return failure.code();
        }
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialEntity material = group.materials().get(ref.materialId());
            MaterialVersionEntity version = group.versions().get(ref.materialVersionId());
            if (material == null || version == null) {
                return "MATERIAL_CANDIDATE_MISMATCH";
            }
            String failure = validateActivationCandidate(material, version, ref, reviewRequestId);
            if (failure != null) {
                return failure;
            }
        }
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialEntity material = group.materials().get(ref.materialId());
            MaterialVersionEntity version = group.versions().get(ref.materialVersionId());
            if (version.status() == MaterialVersionStatus.AVAILABLE) {
                version.clearJointReview();
                continue;
            }
            MaterialVersionEntity old = availableFor(group, material.id(), version.id());
            if (old != null) {
                retireOld(material, old, now);
            }
            version.activate(now);
            version.clearJointReview();
            material.advanceSourceRevision();
            versions.flush();
        }
        publications.visibilityChanged();
        return null;
    }

    @Transactional
    public void invalidateJointMaterials(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            String reason, Instant now) {
        LockedGroup group;
        try {
            group = lockGroup(reviewRequestId, refs, false);
        } catch (MaterialFailure failure) {
            return;
        }
        for (MaterialPorts.JointMaterialRef ref : sorted(refs)) {
            MaterialEntity material = group.materials().get(ref.materialId());
            MaterialVersionEntity version = group.versions().get(ref.materialVersionId());
            if (material == null || version == null) {
                continue;
            }
            if (version.status() == MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
                var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(),
                        version.id(), material.sourceRevision() + 1, version.indexInputDigest());
                publications.lockLatestReceipt(candidate).ifPresent(receipt -> cleanupVerified(candidate, receipt, now));
                version.publicationInvalidated();
                version.clearJointReview();
            } else if (version.status() == MaterialVersionStatus.PUBLICATION_FAILED) {
                version.publicationInvalidated();
                version.clearJointReview();
            }
        }
        versions.flush();
    }

    private MaterialPorts.DraftMaterial draftState(MaterialEntity material, UUID actorId, boolean admin) {
        MaterialVersionEntity available = versions.available(material.id(), false).orElse(null);
        List<MaterialVersionEntity> all = versions.byMaterial(material.id());
        MaterialVersionEntity target = targetVersion(available, all);
        MaterialFileEntity file = target == null ? null : files.active(target.id(), false).orElse(null);
        boolean bindable = isBindable(target, file);
        return new MaterialPorts.DraftMaterial(material.id(), material.name(), material.id(),
                file == null ? null : file.fileName(), file == null ? null : file.mediaType(),
                available == null ? null : available.id(), available == null ? null : available.versionNo(),
                target == null ? null : target.id(), target == null ? null : target.versionNo(),
                target == null ? null : target.status().name(), file == null ? null : file.id(),
                file == null ? null : file.uploadState().name(), file == null ? null : file.extractionState().name(),
                bindable, admin || material.currentMaintainerId().equals(actorId));
    }

    private static MaterialVersionEntity targetVersion(MaterialVersionEntity available,
            List<MaterialVersionEntity> all) {
        return all.stream().filter(v -> TARGET_STATUSES.contains(v.status())).findFirst()
                .orElse(fallbackVersion(available, all));
    }

    private static MaterialVersionEntity fallbackVersion(MaterialVersionEntity available,
            List<MaterialVersionEntity> all) {
        if (available != null) {
            return available;
        }
        return all.isEmpty() ? null : all.getFirst();
    }

    private static boolean isBindable(MaterialVersionEntity target, MaterialFileEntity file) {
        if (target == null || file == null || file.uploadState() != MaterialUploadState.CONFIRMED) {
            return false;
        }
        MaterialVersionStatus status = target.status();
        return status == MaterialVersionStatus.EDITING || status == MaterialVersionStatus.PENDING_REVIEW
                || status == MaterialVersionStatus.AVAILABLE;
    }

    private LockedGroup lockGroup(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            boolean requireReservation) {
        return lockGroup(reviewRequestId, refs, Set.of(), requireReservation);
    }

    private LockedGroup lockGroup(UUID reviewRequestId, List<MaterialPorts.JointMaterialRef> refs,
            Collection<UUID> additionalMaterialIds, boolean requireReservation) {
        if (refs == null || refs.isEmpty()) {
            throw MaterialFailure.conflict("MATERIAL_CANDIDATE_MISMATCH", "The joint review has no material candidates.");
        }
        Set<UUID> jointMaterialIds = new TreeSet<>();
        for (MaterialPorts.JointMaterialRef ref : refs) {
            jointMaterialIds.add(ref.materialId());
        }
        Set<UUID> materialIds = new TreeSet<>(jointMaterialIds);
        materialIds.addAll(additionalMaterialIds);
        List<MaterialEntity> lockedMaterials = materials.lockByIds(List.copyOf(materialIds));
        materials.refreshLocked(lockedMaterials);
        Map<UUID, MaterialEntity> byMaterial = new HashMap<>();
        for (MaterialEntity material : lockedMaterials) {
            byMaterial.put(material.id(), material);
        }
        if (!byMaterial.keySet().containsAll(jointMaterialIds)) {
            throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found.");
        }
        Set<UUID> versionIds = new TreeSet<>();
        for (MaterialPorts.JointMaterialRef ref : refs) {
            versionIds.add(ref.materialVersionId());
        }
        for (MaterialVersionEntity available : versions.availableByMaterialIds(List.copyOf(materialIds))) {
            versionIds.add(available.id());
        }
        Map<UUID, MaterialVersionEntity> byVersion = new HashMap<>();
        for (UUID versionId : versionIds) {
            MaterialVersionEntity version = versions.find(versionId, true).orElse(null);
            if (version == null) {
                throw MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND", "Material version not found.");
            }
            byVersion.put(versionId, version);
        }
        if (requireReservation) {
            for (MaterialPorts.JointMaterialRef ref : refs) {
                requireGroupCandidate(new LockedGroup(byMaterial, byVersion), ref, reviewRequestId);
            }
        }
        return new LockedGroup(byMaterial, byVersion);
    }

    private static Set<UUID> activationMaterialIds(List<MaterialPorts.ActivationTarget> activationTargets) {
        Set<UUID> materialIds = new TreeSet<>();
        if (activationTargets == null) {
            return materialIds;
        }
        for (MaterialPorts.ActivationTarget target : activationTargets) {
            if (target != null && target.materialId() != null) {
                materialIds.add(target.materialId());
            }
        }
        return materialIds;
    }

    private MaterialVersionEntity requireGroupCandidate(LockedGroup group, MaterialPorts.JointMaterialRef ref,
            UUID reviewRequestId) {
        MaterialEntity material = group.materials().get(ref.materialId());
        MaterialVersionEntity version = group.versions().get(ref.materialVersionId());
        if (material == null || version == null) {
            throw MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND", "Material version not found.");
        }
        requireReference(material, version, ref, true);
        if (!Objects.equals(version.jointReviewRequestId(), reviewRequestId)) {
            throw MaterialFailure.conflict("MATERIAL_CANDIDATE_MISMATCH",
                    "The material version does not belong to this joint review.");
        }
        return version;
    }

    private void requireReference(MaterialEntity material, MaterialVersionEntity version,
            MaterialPorts.JointMaterialRef ref, boolean requireActiveFile) {
        if (!version.materialId().equals(material.id())) {
            throw MaterialFailure.conflict("MATERIAL_CANDIDATE_MISMATCH", "The version belongs to another material.");
        }
        MaterialFileEntity active = files.active(version.id(), false).orElse(null);
        if (active == null || !active.id().equals(ref.materialFileId())) {
            if (requireActiveFile) {
                throw MaterialFailure.conflict("MATERIAL_FILE_CHANGED", "The frozen material file changed.");
            }
            MaterialFileEntity frozen = files.find(ref.materialFileId(), false).orElse(null);
            if (frozen == null || !frozen.versionId().equals(version.id())) {
                throw MaterialFailure.conflict("MATERIAL_FILE_CHANGED", "The frozen material file is missing.");
            }
        }
    }

    private MaterialEntity requireMaintainerLocked(UUID materialId, UUID actorId, boolean admin) {
        MaterialEntity material = materials.require(materialId, true);
        if (!admin && !material.currentMaintainerId().equals(actorId)) {
            throw MaterialFailure.forbidden("MATERIAL_NOT_MAINTAINED", "You do not maintain this material.");
        }
        return material;
    }

    private static void requireAdmin(String reviewerRole) {
        if (!"ADMIN".equals(reviewerRole)) {
            throw MaterialFailure.forbidden("REVIEW_FORBIDDEN", "Only an administrator can decide a review.");
        }
    }

    private MaterialFileEntity activeFile(UUID versionId, UUID expectedFileId) {
        MaterialFileEntity file = files.active(versionId, false).orElse(null);
        if (file == null || (expectedFileId != null && !file.id().equals(expectedFileId))) {
            throw MaterialFailure.conflict("MATERIAL_FILE_CHANGED", "The frozen material file changed.");
        }
        return file;
    }

    private static MaterialFileEntity missingFile(MaterialPorts.JointMaterialRef ref) {
        MaterialFileEntity file = new MaterialFileEntity(ref.materialFileId(), ref.materialVersionId(),
                UUID.randomUUID(), "", "application/octet-stream", 0, Instant.EPOCH);
        return file;
    }

    private void ensureExtraction(MaterialVersionEntity version, MaterialFileEntity file, String fingerprint,
            Instant now) {
        MaterialExtractionEntity latest = extractions.latest(version.id()).orElse(null);
        if (latest == null || !latest.sourceFileSetFingerprint().equals(fingerprint)) {
            extractionTasks.schedule(version, file, fingerprint, now);
        }
    }

    private String requireReadyExtraction(MaterialVersionEntity version, MaterialFileEntity file) {
        if (file.uploadState() != MaterialUploadState.CONFIRMED || version.fileSetFingerprint() == null
                || !version.fileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "The frozen file is not ready.");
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
        long sourceRevision = material.sourceRevision();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), version.id(),
                sourceRevision + 1, version.indexInputDigest());
        tasks.indexWrite(new PublicationPort.Intent(candidate, null, sourceRevision,
                version.fileSetFingerprint()), now);
    }

    private String validateActivationCandidate(MaterialEntity material, MaterialVersionEntity version,
            MaterialPorts.JointMaterialRef ref, UUID reviewRequestId) {
        if (version.status() == MaterialVersionStatus.PUBLICATION_FAILED) {
            return "MATERIAL_PUBLICATION_FAILED";
        }
        if (version.status() == MaterialVersionStatus.AVAILABLE) {
            return null;
        }
        if (version.status() != MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
            return "MATERIAL_CANDIDATE_STATE_CHANGED";
        }
        if (!Objects.equals(version.jointReviewRequestId(), reviewRequestId)) {
            return "MATERIAL_CANDIDATE_MISMATCH";
        }
        MaterialFileEntity file = files.active(version.id(), false).orElse(null);
        if (file == null || !file.id().equals(ref.materialFileId())
                || file.uploadState() != MaterialUploadState.CONFIRMED) {
            return "MATERIAL_FILE_CHANGED";
        }
        if (version.fileSetFingerprint() == null
                || !version.fileSetFingerprint().equals(MaterialExtractions.fingerprint(file))) {
            return "MATERIAL_SOURCE_CHANGED";
        }
        MaterialExtractionEntity extraction = extractions.latest(version.id()).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.READY
                || !extraction.sourceFileSetFingerprint().equals(version.fileSetFingerprint())
                || version.indexInputDigestOrNull() == null
                || !version.indexInputDigestOrNull().equals(extraction.contentHash())) {
            return "MATERIAL_SOURCE_CHANGED";
        }
        return null;
    }

    private MaterialPorts.JointMaterialState state(MaterialEntity material, MaterialVersionEntity version,
            MaterialFileEntity file) {
        return new MaterialPorts.JointMaterialState(material.id(), version.id(), file.id(), version.versionNo(),
                material.name(), file.fileName(), file.mediaType(), file.sizeBytes(), file.uploadState().name(),
                file.extractionState().name(), version.status().name(), material.sourceRevision(),
                version.indexInputDigestOrNull());
    }

    private static MaterialVersionEntity availableFor(LockedGroup group, UUID materialId, UUID exceptVersionId) {
        return group.versions().values().stream()
                .filter(v -> v.materialId().equals(materialId) && !v.id().equals(exceptVersionId)
                        && v.status() == MaterialVersionStatus.AVAILABLE)
                .findFirst().orElse(null);
    }

    private void retireOld(MaterialEntity material, MaterialVersionEntity old, Instant now) {
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.id(), old.id(),
                material.sourceRevision(), old.indexInputDigest());
        publications.lockLatestReceipt(candidate).ifPresent(receipt -> cleanupVerified(candidate, receipt, now));
        MaterialFileEntity oldFile = files.active(old.id(), false).orElse(null);
        if (oldFile != null && oldFile.objectId() != null) {
            objects.find(oldFile.objectId(), true).ifPresent(object -> cleanup(object, now));
        }
        old.supersede();
        versions.flush();
    }

    private void cleanupVerified(PublicationPort.Candidate candidate, PublicationPort.Receipt receipt,
            Instant now) {
        if (receipt == null || receipt.outcome() != PublicationPort.Outcome.VERIFIED
                || receipt.verification() == null || receipt.verification().indexScope() == null
                || receipt.verification().indexScope().isBlank()) {
            return;
        }
        tasks.indexCleanup(new PublicationPort.RetiredScope(candidate, receipt.verification().indexScope()), now);
    }

    private void cleanup(MaterialObjectEntity object, Instant now) {
        object.cleanupPending();
        tasks.cleanup(object.id(), object.objectKey(), now);
    }

    private static List<MaterialPorts.JointMaterialRef> sorted(List<MaterialPorts.JointMaterialRef> refs) {
        return refs.stream()
                .sorted(Comparator.comparing(MaterialPorts.JointMaterialRef::materialId)
                        .thenComparing(MaterialPorts.JointMaterialRef::materialVersionId))
                .toList();
    }

    private record LockedGroup(Map<UUID, MaterialEntity> materials,
            Map<UUID, MaterialVersionEntity> versions) { }
}
