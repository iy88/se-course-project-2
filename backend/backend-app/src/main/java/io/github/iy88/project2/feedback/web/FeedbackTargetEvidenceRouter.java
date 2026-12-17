package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.course.CoursePortsAdapter;
import io.github.iy88.project2.material.review.MaterialFeedbackPorts;

import java.util.List;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Routes feedback target evidence to the owning slice: the course slice resolves course, chapter
 * and section targets, and the material slice resolves material targets.
 */
@Component
@Primary
class FeedbackTargetEvidenceRouter implements FeedbackPorts.TargetEvidence {
    private final CoursePortsAdapter courses;
    private final MaterialFeedbackPorts materials;

    FeedbackTargetEvidenceRouter(CoursePortsAdapter courses, MaterialFeedbackPorts materials) {
        this.courses = courses;
        this.materials = materials;
    }

    @Override
    public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        if (target != null && target.type() == FeedbackPorts.TargetType.MATERIAL) {
            return materials.resolve(actor, target, requestedMaterials);
        }
        return courses.resolve(actor, target, requestedMaterials);
    }
}
