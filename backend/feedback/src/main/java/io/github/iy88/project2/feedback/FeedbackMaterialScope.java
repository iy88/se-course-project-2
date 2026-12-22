package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.util.UUID;

import org.springframework.stereotype.Service;

/** Authorizes material revision binding against the feedback evidence scope fixed at submission. */
@Service
class FeedbackMaterialScope implements FeedbackPorts.FeedbackScope {
    private final FeedbackRepository feedbacks;

    FeedbackMaterialScope(FeedbackRepository feedbacks) {
        this.feedbacks = feedbacks;
    }

    @Override
    public boolean allowsMaterial(UUID feedbackId, UUID materialId) {
        if (feedbackId == null || materialId == null) {
            return false;
        }
        FeedbackEntity feedback = feedbacks.find(feedbackId).orElse(null);
        if (feedback == null) {
            return false;
        }
        if (feedback.qa != null) {
            return feedback.qa.materialIds().contains(materialId);
        }
        return feedbacks.relatedMaterials(feedbackId).stream()
                .anyMatch(material -> materialId.equals(material.materialId()));
    }
}
