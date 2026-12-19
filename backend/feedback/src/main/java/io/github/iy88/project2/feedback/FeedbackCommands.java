package io.github.iy88.project2.feedback;

import java.util.List;
import java.util.UUID;

/** Commands accepted by the feedback services; the HTTP adapter maps request bodies onto them. */
public final class FeedbackCommands {
    private FeedbackCommands() {
    }

    public record SubmitFeedback(String targetType, UUID targetId, String type, String description, UUID contentId,
            UUID courseId, List<RelatedMaterial> relatedMaterials, UUID materialOpenVisitId) {
        public SubmitFeedback(String targetType, UUID targetId, String type, String description, UUID contentId,
                UUID courseId, List<RelatedMaterial> relatedMaterials) {
            this(targetType, targetId, type, description, contentId, courseId, relatedMaterials, null);
        }
    }

    public record RelatedMaterial(UUID materialId, UUID materialVersionId) { }

    public record Assignment(String action, String reason, Long expectedRevision, UUID assigneeId) { }

    public record Conclusion(String result, String basis, Boolean needRevision, Long expectedRevision) { }

    public record Dispute(String reason) { }
}
