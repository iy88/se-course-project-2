package io.github.iy88.project2.material.review;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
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
import org.springframework.beans.factory.ObjectProvider;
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
    private final ObjectProvider<CoursePorts> courses;

    public MaterialFeedbackPorts(MaterialRepository materials, MaterialVersionRepository versions,
            MaterialFileRepository files, MaterialReviewRepository reviews,
            MaterialFeedbackRevisionRepository feedbackRevisions, MaterialAccounts accounts,
            ObjectProvider<CoursePorts> courses) {
        this.materials = materials;
        this.versions = versions;
        this.files = files;
        this.reviews = reviews;
        this.feedbackRevisions = feedbackRevisions;
        this.accounts = accounts;
        this.courses = courses;
    }

    @Override
    @Transactional(readOnly = true)
    public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        if (target == null || target.type() != FeedbackPorts.TargetType.MATERIAL || target.targetId() == null) {
            throw MaterialFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        }
        MaterialVersionEntity version = versions.find(target.targetId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_VERSION_NOT_FOUND",
                        "Material version not found."));
        MaterialEntity material = materials.find(version.materialId(), false)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_FOUND", "Material not found."));
        if (version.status() != MaterialVersionStatus.AVAILABLE) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
        MaterialFileEntity file = files.active(version.id(), false)
                .filter(candidate -> candidate.uploadState() == MaterialUploadState.CONFIRMED)
                .orElseThrow(() -> MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public."));
        requirePublicBinding(material.id());
        List<UUID> maintainers = new ArrayList<>();
        UUID maintainerId = material.currentMaintainerId();
        if (maintainerId != null && accounts.eligibleMaintainer(maintainerId)) {
            maintainers.add(maintainerId);
        }
        return new FeedbackPorts.Evidence(target, material.name(), file.id(),
                List.of(new FeedbackPorts.RelatedMaterial(material.id(), version.id())), List.copyOf(maintainers));
    }

    private void requirePublicBinding(UUID materialId) {
        CoursePorts ports = courses.getIfAvailable();
        if (ports == null) {
            throw MaterialFailure.unavailable("Course bindings are temporarily unavailable.");
        }
        CoursePorts.ActiveProjection projection = ports.activeProjection(List.of(), List.of(materialId));
        if (projection.sectionBindings().isEmpty()) {
            throw MaterialFailure.notFound("MATERIAL_NOT_PUBLIC", "The material is not public.");
        }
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
