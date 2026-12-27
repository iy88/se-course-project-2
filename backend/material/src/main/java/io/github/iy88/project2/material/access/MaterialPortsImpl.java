package io.github.iy88.project2.material.access;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionEntity;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.review.MaterialJointReviews;
import io.github.iy88.project2.material.version.MaterialActivationFact;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Implements the material ports consumed by the course and search slices. Lock ordering is
 * material (by id) then version; no provider call is made while those locks are held.
 */
@Component
public class MaterialPortsImpl implements MaterialPorts, MaterialPorts.CourseActivation {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialExtractionRepository extractions;
    private final MaterialExtractionBlockRepository blocks;
    private final MaterialJointReviews jointReviews;

    public MaterialPortsImpl(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialExtractionRepository extractions,
            MaterialExtractionBlockRepository blocks, MaterialJointReviews jointReviews) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.extractions = extractions;
        this.blocks = blocks;
        this.jointReviews = jointReviews;
    }

    @Override
    public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
        MaterialEntity material = materials.require(logicalFileId, false);
        if (material.restrictNewBinding()) {
            throw MaterialFailure.conflict("BINDING_RESTRICTED",
                    "New bindings are restricted for this material.");
        }
        MaterialFileEntity file = bindableFile(material.id());
        return new LogicalFile(material.id(), material.id(), file.fileName(), file.mediaType());
    }

    @Override
    public CreatedForDraft createForDraft(UUID actorId, boolean admin, String name, String versionNote,
            FileInput file, UUID requestId, Instant now) {
        return jointReviews.createForDraft(actorId, admin, name, versionNote, file, requestId, now);
    }

    @Override
    public List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds) {
        return jointReviews.inspectDraftMaterials(actorId, admin, materialIds);
    }

    @Override
    public FrozenJointMaterial freezeForJointReview(UUID actorId, boolean admin, UUID reviewRequestId,
            JointMaterialRef ref, Instant now) {
        return jointReviews.freezeForJointReview(actorId, admin, reviewRequestId, ref, now);
    }

    @Override
    public List<JointMaterialState> inspectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs) {
        return jointReviews.inspectJointMaterials(reviewRequestId, refs);
    }

    @Override
    public void approveJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, Instant now) {
        jointReviews.approveJointMaterials(reviewRequestId, refs, reviewerId, reviewerRole, now);
    }

    @Override
    public void rejectJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, UUID reviewerId,
            String reviewerRole, String reason, Instant now) {
        jointReviews.rejectJointMaterials(reviewRequestId, refs, reviewerId, reviewerRole, reason, now);
    }

    @Override
    public void withdrawJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now) {
        jointReviews.withdrawJointMaterials(reviewRequestId, refs, reason, now);
    }

    @Override
    public JointActivationCheck lockJointMaterialsForActivation(UUID reviewRequestId,
            List<JointMaterialRef> refs, List<ActivationTarget> activationTargets, Instant now) {
        return jointReviews.lockJointMaterialsForActivation(reviewRequestId, refs, activationTargets, now);
    }

    @Override
    public String activateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, Instant now) {
        return jointReviews.activateJointMaterials(reviewRequestId, refs, now);
    }

    @Override
    public void invalidateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, String reason,
            Instant now) {
        jointReviews.invalidateJointMaterials(reviewRequestId, refs, reason, now);
    }

    @Override
    public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference) {
        MaterialEntity material = materials.find(reference.binding().materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (!reference.logicalFileId().equals(material.id())) {
            throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
        }
        MaterialVersionEntity version = versions.available(material.id(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public."));
        MaterialFileEntity file = files.active(version.id(), false)
                .filter(active -> active.uploadState() == MaterialUploadState.CONFIRMED)
                .orElseThrow(() -> MaterialFailure.forbidden("MATERIAL_VERSION_SUPERSEDED",
                        "The material version was superseded."));
        return new ConfirmedOriginal(active(material, version, file), file.id(), material.id(), file.mediaType());
    }

    private MaterialFileEntity bindableFile(UUID materialId) {
        boolean unconfirmed = false;
        for (MaterialVersionEntity version : versions.byMaterial(materialId)) {
            if (version.status() != MaterialVersionStatus.EDITING
                    && version.status() != MaterialVersionStatus.PENDING_REVIEW
                    && version.status() != MaterialVersionStatus.AVAILABLE) {
                continue;
            }
            MaterialFileEntity file = files.active(version.id(), false).orElse(null);
            if (file == null) {
                continue;
            }
            if (file.uploadState() == MaterialUploadState.CONFIRMED) {
                return file;
            }
            unconfirmed = true;
        }
        if (unconfirmed) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The material file is not confirmed.");
        }
        throw MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found.");
    }

    @Override
    public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
        UUID versionId = execution.candidate().candidateId();
        MaterialVersionEntity version = versions.require(versionId, false);
        MaterialEntity material = materials.require(version.materialId(), false);
        if (version.status() != MaterialVersionStatus.APPROVED_PENDING_PUBLICATION) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_INELIGIBLE",
                    "Only an approved pending candidate can be indexed.");
        }
        if (!execution.candidate().subjectId().equals(material.id())
                || execution.candidate().publicationEpoch() != material.sourceRevision() + 1) {
            throw MaterialFailure.conflict("MATERIAL_VERSION_INELIGIBLE", "The publication candidate is stale.");
        }
        String frozenFingerprint = version.fileSetFingerprint();
        MaterialFileEntity file = files.active(versionId, false)
                .orElseThrow(() -> MaterialFailure.conflict("FILE_NOT_CONFIRMED", "The material file is missing."));
        if (file.uploadState() != MaterialUploadState.CONFIRMED || frozenFingerprint == null
                || !frozenFingerprint.equals(MaterialExtractions.fingerprint(file))) {
            throw MaterialFailure.conflict("EXTRACTION_SOURCE_MISMATCH",
                    "The confirmed file no longer matches the frozen source.");
        }
        MaterialExtractionEntity extraction = extractions.latest(versionId).orElseThrow(() ->
                MaterialFailure.conflict("EXTRACTION_NOT_READY", "Extraction has not finished."));
        if (extraction.status() == MaterialExtractionState.FAILED) {
            throw MaterialFailure.conflict("EXTRACTION_FAILED", "Extraction failed.");
        }
        if (extraction.status() != MaterialExtractionState.READY) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_READY", "Extraction has not finished.");
        }
        if (!frozenFingerprint.equals(extraction.sourceFileSetFingerprint())
                || !version.indexInputDigest().equals(extraction.contentHash())
                || !version.indexInputDigest().equals(execution.candidate().inputDigest())) {
            throw MaterialFailure.conflict("EXTRACTION_SOURCE_MISMATCH",
                    "The extraction result belongs to a different source.");
        }
        List<Block> result = new ArrayList<>();
        for (MaterialExtractionBlockEntity block : blocks.byExtraction(extraction.id())) {
            result.add(new Block(UUID.nameUUIDFromBytes((extraction.id() + ":" + block.ordinal()).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8)), block.fileId(), block.ordinal(), block.unitRef(),
                    block.text()));
        }
        var source = new ActiveMaterial(material.id(), version.id(), material.sourceRevision(),
                execution.candidate().publicationEpoch(), frozenFingerprint, material.name());
        return new FrozenMaterial(source, extraction.attempt(), extraction.contentHash(),
                result);
    }

    @Override
    public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
        Map<UUID, ActiveMaterial> byMaterial = new HashMap<>();
        for (MaterialActivationFact fact : files.activeByMaterial(materialIds)) {
            if (fact.fileSetFingerprint() == null) {
                throw MaterialFailure.conflict("MATERIAL_VERSION_UNFROZEN",
                        "The material version has no frozen source fingerprint.");
            }
            byMaterial.put(fact.materialId(), active(fact));
        }
        return materialIds.stream().filter(byMaterial::containsKey).map(byMaterial::get).toList();
    }

    @Override
    public Optional<List<ActivationEvidence>> lockAndValidate(List<ActivationTarget> targets) {
        return validateTargets(targets, false);
    }

    @Override
    public Optional<List<ActivationEvidence>> lockForEvidence(List<ActivationTarget> targets) {
        return validateTargets(targets, true);
    }

    private Optional<List<ActivationEvidence>> validateTargets(List<ActivationTarget> targets, boolean readOnly) {
        if (targets.isEmpty()) {
            return Optional.of(List.of());
        }
        if (!targets.stream().allMatch(MaterialPortsImpl::validTargetShape)) {
            return Optional.empty();
        }
        List<ActivationTarget> ordered = new ArrayList<>(targets);
        ordered.sort((left, right) -> left.materialId().compareTo(right.materialId()));
        List<UUID> materialIds = ordered.stream().map(ActivationTarget::materialId).distinct().toList();
        Map<UUID, MaterialActivationFact> facts = lockCurrentMaterials(materialIds, readOnly);
        if (facts.size() != materialIds.size()) {
            return Optional.empty();
        }
        List<ActivationEvidence> evidence = new ArrayList<>();
        for (ActivationTarget target : ordered) {
            ActivationEvidence item = activation(target, facts.get(target.materialId()));
            if (item == null) {
                return Optional.empty();
            }
            evidence.add(item);
        }
        return Optional.of(List.copyOf(evidence));
    }

    private static boolean validTargetShape(ActivationTarget target) {
        if (target == null || target.materialId() == null) {
            return false;
        }
        if ((target.logicalFileId() == null) != (target.displayMode() == null)) {
            return false;
        }
        return target.logicalFileId() == null || target.logicalFileId().equals(target.materialId());
    }

    private Map<UUID, MaterialActivationFact> lockCurrentMaterials(List<UUID> materialIds, boolean readOnly) {
        var parents = readOnly ? materials.lockForRead(materialIds) : materials.lockByIds(materialIds);
        if (parents.size() != materialIds.size()) {
            return Map.of();
        }
        // Managed entities may predate the locks. Only use their immutable keys here.
        Map<UUID, UUID> versionsByMaterial = new HashMap<>();
        var available = readOnly ? versions.lockAvailableForRead(materialIds)
                : versions.lockAvailableByMaterialIds(materialIds);
        for (MaterialVersionEntity version : available) {
            if (versionsByMaterial.put(version.materialId(), version.id()) != null) {
                return Map.of();
            }
        }
        if (!versionsByMaterial.keySet().containsAll(materialIds)) {
            return Map.of();
        }
        List<UUID> versionIds = versionsByMaterial.values().stream().sorted().toList();
        Map<UUID, MaterialActivationFact> facts = new HashMap<>();
        for (MaterialActivationFact fact : files.activationFacts(versionIds)) {
            if (!fact.versionId().equals(versionsByMaterial.get(fact.materialId()))
                    || facts.put(fact.materialId(), fact) != null) {
                return Map.of();
            }
        }
        return facts;
    }

    private static ActivationEvidence activation(ActivationTarget target, MaterialActivationFact fact) {
        if (fact == null || fact.restrictNewBinding()
                || fact.currentMaintainerId() == null || fact.fileSetFingerprint() == null
                || fact.fileId() == null || fact.objectId() == null) {
            return null;
        }
        if (!fact.fileSetFingerprint().equals(MaterialExtractions.fingerprint(fact.fileId(), fact.objectId()))) {
            return null;
        }
        if (target.displayMode() != null && !compatible(target.displayMode(), fact.mediaType())) {
            return null;
        }
        return new ActivationEvidence(target, active(fact), fact.fileId());
    }

    private static ActiveMaterial active(MaterialActivationFact fact) {
        return new ActiveMaterial(fact.materialId(), fact.versionId(), fact.sourceRevision(),
                fact.sourceRevision(), fact.fileSetFingerprint(), fact.materialName(), fact.mediaType());
    }

    private static ActiveMaterial active(MaterialEntity material, MaterialVersionEntity version,
            MaterialFileEntity file) {
        String fingerprint = version.fileSetFingerprint();
        if (fingerprint == null) {
            if (version.status() != MaterialVersionStatus.EDITING) {
                throw MaterialFailure.conflict("MATERIAL_VERSION_UNFROZEN",
                        "The material version has no frozen source fingerprint.");
            }
            fingerprint = MaterialExtractions.fingerprint(file);
        }
        return new ActiveMaterial(material.id(), version.id(), material.sourceRevision(),
                material.sourceRevision(), fingerprint, material.name(), file.mediaType());
    }

    private static boolean compatible(CoursePorts.DisplayMode mode, String mediaType) {
        return switch (mode) {
            case IMAGE -> mediaType != null && mediaType.startsWith("image/");
            case PDF -> "application/pdf".equalsIgnoreCase(mediaType);
            case DOWNLOAD -> true;
        };
    }
}
