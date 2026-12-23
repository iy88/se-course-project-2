package io.github.iy88.project2.feedback;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Consumer boundary for the QA owner. Binding locks the session and joins the feedback transaction. */
public interface QaFeedbackEvidence {
    EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType, UUID targetId);

    FeedbackViews.FeedbackQuestion ownerContext(UUID feedbackId, UUID ownerId, UUID questionVersionId,
            UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds);

    ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewer);

    record EvidenceBinding(String fingerprint, UUID questionVersionId, UUID answerVersionId,
            Set<UUID> citationIds, Set<UUID> relatedMaterialIds) { }

    record ReadOnlyEvidence(UUID feedbackId, UUID questionVersionId, String text, UUID answerVersionId,
            List<Part> parts, List<Citation> citations) { }

    record Part(String partId, String kind, String markdown, List<UUID> citationIds) { }

    record Citation(UUID citationId, UUID materialId, UUID materialVersionId, UUID materialFileId,
            String titleSnapshot, List<Locator> locators, Integer ordinal) { }

    record Locator(String unitRef, Integer start, Integer end) { }
}
