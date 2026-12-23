package io.github.iy88.project2.contracts.course;

import java.util.List;
import java.util.UUID;

public interface FeedbackPorts {
    enum TargetType { COURSE, CHAPTER, SECTION, MATERIAL }

    record Target(TargetType type, UUID targetId, UUID courseId, UUID contentId, UUID materialOpenVisitId) {
        public Target(TargetType type, UUID targetId, UUID courseId, UUID contentId) {
            this(type, targetId, courseId, contentId, null);
        }
    }

    record RelatedMaterial(UUID materialId, UUID materialVersionId) { }

    record Evidence(Target target, String label, UUID fileId, List<RelatedMaterial> authorizedMaterials,
            List<UUID> currentMaintainerIds) { }

    record Revision(UUID versionId, String versionNote) { }

    record MaterialRevision(UUID materialId, Revision currentAvailableVersion, Revision candidateVersion,
            String auditOutcome, String visibleReasonSummary) { }

    interface TargetEvidence {
        Evidence resolve(CoursePorts.Subject actor, Target target, List<RelatedMaterial> requestedMaterials);
    }

    record TargetDescription(List<String> coursePath, List<String> relatedMaterialTitles) { }

    interface TargetDescriptions {
        TargetDescription describe(Target target, List<UUID> materialIds);
    }

    interface FeedbackScope {
        boolean allowsMaterial(UUID feedbackId, UUID materialId);
    }

    interface MaterialRevisions {
        List<MaterialRevision> studentVisibleRevisions(UUID feedbackId, List<UUID> materialIds);
    }
}
