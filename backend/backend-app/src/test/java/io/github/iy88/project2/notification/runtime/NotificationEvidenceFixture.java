package io.github.iy88.project2.notification.runtime;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicit feedback target evidence fixture with mutable maintainer eligibility. */
final class NotificationEvidenceFixture implements FeedbackPorts.TargetEvidence, FeedbackPorts.MaterialRevisions {
    private final Map<UUID, String> labels = new HashMap<>();
    private final Map<UUID, List<UUID>> maintainers = new HashMap<>();

    void target(UUID targetId, String label, List<UUID> maintainerIds) {
        labels.put(targetId, label);
        maintainers(targetId, maintainerIds);
    }

    void maintainers(UUID targetId, List<UUID> maintainerIds) {
        maintainers.put(targetId, List.copyOf(maintainerIds));
    }

    @Override
    public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        return new FeedbackPorts.Evidence(target,
                labels.getOrDefault(target.targetId(), "测试反馈目标"), null, List.of(),
                maintainers.getOrDefault(target.targetId(), List.of()));
    }

    @Override
    public List<FeedbackPorts.MaterialRevision> studentVisibleRevisions(UUID feedbackId, List<UUID> materialIds) {
        return List.of();
    }
}
