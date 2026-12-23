package io.github.iy88.project2.material.review;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.access.MaterialOpenFactRepository;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.version.MaterialEntity;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Material side of the shared feedback flow: fixed target evidence for a material version and the
 * student-visible revision receipt projection. The feedback slice owns the form, API and workflow.
 */
@Component
public class MaterialFeedbackPorts implements FeedbackPorts.TargetEvidence, FeedbackPorts.MaterialRevisions {
    private final MaterialRepository materials;
    private final MaterialVersionRepository versions;
    private final MaterialFileRepository files;
    private final MaterialReviewRepository reviews;
    private final MaterialFeedbackRevisionRepository feedbackRevisions;
    private final MaterialAccounts accounts;
    private final CoursePorts courses;
    private final MaterialOpenFactRepository opens;

    public MaterialFeedbackPorts(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialFeedbackRevisionRepository feedbackRevisions, MaterialAccounts accounts,
            CoursePorts courses, MaterialOpenFactRepository opens) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.reviews = reviews;
        this.feedbackRevisions = feedbackRevisions;
        this.accounts = accounts;
        this.courses = courses;
        this.opens = opens;
    }

    @Override
    @Transactional(readOnly = true)
    public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        if (actor == null || actor.accountId() == null || target == null
                || target.type() != FeedbackPorts.TargetType.MATERIAL || target.targetId() == null) {
            throw MaterialFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        }
        MaterialVersionEntity version = versions.find(target.targetId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND",
                        "Material version not found."));
        MaterialEntity material = materials.find(version.materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (isExistingEvidence(version, requestedMaterials)) {
            UUID fileId = files.active(version.id(), false).map(MaterialFileEntity::id).orElse(null);
            return new FeedbackPorts.Evidence(target, material.name(), fileId,
                    List.of(new FeedbackPorts.RelatedMaterial(material.id(), version.id())), maintainers(material));
        }
        if (target.materialOpenVisitId() == null) {
            throw missingReferenceOpen();
        }
        var opened = opens.byActorAndVisit(actor.accountId(), target.materialOpenVisitId(), false)
                .filter(fact -> "REFERENCE".equals(fact.source()) && fact.referenceId() != null
                        && version.id().equals(fact.materialVersionId()) && material.id().equals(fact.materialId()))
                .orElseThrow(MaterialFeedbackPorts::missingReferenceOpen);
        if (version.status() != MaterialVersionStatus.AVAILABLE
                && version.status() != MaterialVersionStatus.SUPERSEDED) {
            throw MaterialFailure.unprocessable("FEEDBACK_TARGET_NOT_FEEDBACKABLE",
                    "The material version cannot receive feedback.");
        }
        var scope = new CoursePorts.SectionContext(opened.courseId(), opened.contentId(), opened.sectionId());
        var reference = courses.resolveReference(actor, scope, opened.referenceId());
        if (reference == null || !material.id().equals(reference.binding().materialId())) {
            throw missingReferenceOpen();
        }
        var frozen = new FeedbackPorts.Target(target.type(), version.id(), opened.courseId(), opened.contentId());
        return new FeedbackPorts.Evidence(frozen, material.name(), opened.fileId(),
                List.of(new FeedbackPorts.RelatedMaterial(material.id(), version.id())), maintainers(material));
    }

    @Transactional(readOnly = true)
    public List<String> feedbackTitles(List<UUID> materialIds) {
        return materials.byIds(materialIds).stream().map(MaterialEntity::name).sorted().toList();
    }

    private static MaterialFailure missingReferenceOpen() {
        return MaterialFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Open the published material reference first.");
    }

    private static boolean isExistingEvidence(MaterialVersionEntity version,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        if (requestedMaterials == null || requestedMaterials.isEmpty()) {
            return false;
        }
        return requestedMaterials.stream().anyMatch(material -> material != null
                && version.materialId().equals(material.materialId())
                && version.id().equals(material.materialVersionId()));
    }

    private List<UUID> maintainers(MaterialEntity material) {
        List<UUID> maintainers = new ArrayList<>();
        UUID maintainerId = material.currentMaintainerId();
        if (maintainerId != null && accounts.eligibleMaintainer(maintainerId)) {
            maintainers.add(maintainerId);
        }
        return List.copyOf(maintainers);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FeedbackPorts.MaterialRevision> studentVisibleRevisions(UUID feedbackId, List<UUID> materialIds) {
        if (feedbackId == null || materialIds == null || materialIds.isEmpty()) {
            return List.of();
        }
        List<FeedbackPorts.MaterialRevision> result = new ArrayList<>();
        materialIds.stream().filter(Objects::nonNull).distinct().sorted().forEach(materialId -> {
            FeedbackPorts.MaterialRevision revision = revision(feedbackId, materialId);
            if (revision != null) {
                result.add(revision);
            }
        });
        return List.copyOf(result);
    }

    private FeedbackPorts.MaterialRevision revision(UUID feedbackId, UUID materialId) {
        MaterialFeedbackRevisionEntity link = feedbackRevisions.latest(feedbackId, materialId).orElse(null);
        if (link == null) {
            return null;
        }
        MaterialVersionEntity candidate = versions.find(link.candidateVersionId(), false).orElse(null);
        if (candidate == null || !candidate.materialId().equals(materialId)) {
            return null;
        }
        MaterialReviewEntity review = reviews.byVersion(candidate.id()).orElse(null);
        if (review == null || review.visibleReasonSummary() == null
                || review.visibleReasonSummary().isBlank()) {
            return null;
        }
        FeedbackPorts.Revision current = versions.available(materialId, false)
                .map(version -> new FeedbackPorts.Revision(version.id(), version.versionNote()))
                .orElse(null);
        FeedbackPorts.Revision candidateView = new FeedbackPorts.Revision(candidate.id(), candidate.versionNote());
        return new FeedbackPorts.MaterialRevision(materialId, current, candidateView,
                review.decision().name(), review.visibleReasonSummary());
    }
}
