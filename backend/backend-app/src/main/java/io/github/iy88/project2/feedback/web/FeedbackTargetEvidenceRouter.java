package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CoursePortsAdapter;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.review.MaterialFeedbackPorts;

import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Routes feedback target evidence to the owning slice: the course slice resolves course, chapter
 * and section targets, and the material slice resolves material targets.
 */
@Component
@Primary
class FeedbackTargetEvidenceRouter implements FeedbackPorts.TargetEvidence, FeedbackPorts.TargetDescriptions {
    private final CoursePortsAdapter courses;
    private final MaterialFeedbackPorts materials;

    FeedbackTargetEvidenceRouter(CoursePortsAdapter courses, MaterialFeedbackPorts materials) {
        this.courses = courses;
        this.materials = materials;
    }

    @Override
    public FeedbackPorts.Evidence resolve(CoursePorts.Subject actor, FeedbackPorts.Target target,
            List<FeedbackPorts.RelatedMaterial> requestedMaterials) {
        try {
            if (target != null && target.type() == FeedbackPorts.TargetType.MATERIAL) {
                return materials.resolve(actor, target, requestedMaterials);
            }
            return courses.resolve(actor, target, requestedMaterials);
        } catch (MaterialFailure failure) {
            throw translate(failure.statusCode(), failure.code(), failure.getMessage());
        } catch (CourseFailure failure) {
            throw translate(failure.status(), failure.code(), failure.getMessage());
        }
    }

    @Override
    public FeedbackPorts.TargetDescription describe(FeedbackPorts.Target target, List<UUID> materialIds) {
        var path = courses.feedbackPath(target, materialIds);
        var titles = target.type() == FeedbackPorts.TargetType.MATERIAL || materialIds.isEmpty()
                ? List.<String>of() : materials.feedbackTitles(materialIds);
        return new FeedbackPorts.TargetDescription(path, titles);
    }

    private static FeedbackFailure translate(int status, String code, String message) {
        if (status == 404 || status == 403) {
            return FeedbackFailure.targetNotFound();
        }
        if (status == 503) {
            return FeedbackFailure.unavailable();
        }
        return new FeedbackFailure(status, code, message);
    }
}
