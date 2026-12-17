package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional creation of one feedback receipt: evidence snapshot, assignment, related materials,
 * and the first history event commit together.
 */
@Service
public class FeedbackSubmissionWriter {
    private final FeedbackRepository feedbacks;
    private final FeedbackTargets targets;
    private final FeedbackNotifications notifications;

    FeedbackSubmissionWriter(FeedbackRepository feedbacks, FeedbackTargets targets) {
        this(feedbacks, targets, null, null);
    }

    @Autowired
    FeedbackSubmissionWriter(FeedbackRepository feedbacks, FeedbackTargets targets,
            ObjectProvider<NotificationRegistration> registration,
            ObjectProvider<ActiveAdministratorReader> administrators) {
        this.feedbacks = feedbacks;
        this.targets = targets;
        this.notifications = new FeedbackNotifications(
                registration == null ? null : registration.getIfAvailable(),
                administrators == null ? null : administrators.getIfAvailable());
    }

    @Transactional
    public FeedbackViews.FeedbackSubmitResult create(UUID actorId, AccessLevel accessLevel, String idempotencyKey,
            String payloadHash, FeedbackDraft draft, FeedbackPorts.Evidence evidence, String fingerprint,
            List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        var duplicate = feedbacks.findByBusinessKey(actorId, fingerprint, draft.type());
        if (duplicate.isPresent()) {
            return FeedbackSubmissionResolution.resolve(duplicate.get(), idempotencyKey, payloadHash);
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
        if (assignee == null && draft.type() == FeedbackType.MATERIAL_CONTENT) {
            notifications.toAdministrators(feedback.id(), "created",
                    NotificationEvents.FEEDBACK_ADMIN_FALLBACK, now);
        }
        return feedback.submissionReceipt();
    }
}
