package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional creation of one feedback receipt: evidence snapshot, assignment, related materials,
 * and the first history event commit together.
 */
@Service
public class FeedbackSubmissionWriter {
    private final FeedbackRepository feedbacks;
    private final FeedbackTargets targets;

    FeedbackSubmissionWriter(FeedbackRepository feedbacks, FeedbackTargets targets) {
        this.feedbacks = feedbacks;
        this.targets = targets;
    }

    @Transactional
    public FeedbackViews.FeedbackSubmitResult create(UUID actorId, AccessLevel accessLevel, String idempotencyKey,
            String payloadHash, FeedbackDraft draft, FeedbackPorts.Evidence evidence, String fingerprint,
            List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        var duplicate = feedbacks.findByBusinessKey(actorId, fingerprint, draft.type());
        if (duplicate.isPresent()) {
            throw FeedbackFailure.alreadySubmitted(duplicate.get().id(), duplicate.get().stage().wireValue());
        }
        FeedbackViews.FeedbackAssignee assignee = targets.maintainer(evidence);
        String transferReason = assignee == null ? FeedbackSubmissions.NO_MAINTAINER : null;
        Instant now = Instant.now();
        var feedback = FeedbackEntity.create(UUID.randomUUID(),
                new FeedbackEntity.Draft(actorId, evidence.target(), evidence.label(), evidence.fileId(),
                        draft.type(), draft.description(), now),
                assignee, transferReason, fingerprint, idempotencyKey, payloadHash);
        feedbacks.add(feedback);
        feedbacks.addRelatedMaterials(feedback.id(), materials);
        feedbacks.addEvent(FeedbackEventEntity.record(feedback.id(), FeedbackEventEntity.Kind.SUBMITTED,
                targets.actor(actorId, FeedbackTargets.roleOf(accessLevel)), null, FeedbackStage.PENDING, null,
                feedback.revision(), now));
        return feedback.submissionReceipt();
    }
}
