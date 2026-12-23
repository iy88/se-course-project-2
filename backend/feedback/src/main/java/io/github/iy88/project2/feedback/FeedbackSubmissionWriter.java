package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
    private final FeedbackNotifications notifications;
    private final Optional<QaFeedbackEvidence> qa;

    FeedbackSubmissionWriter(FeedbackRepository feedbacks, FeedbackTargets targets,
            NotificationRegistration registration, ActiveAdministratorReader administrators,
            Optional<QaFeedbackEvidence> qa) {
        this.qa = qa;
        this.feedbacks = feedbacks;
        this.targets = targets;
        this.notifications = new FeedbackNotifications(registration, administrators);
    }

    @Transactional
    public FeedbackViews.FeedbackSubmitResult createQa(UUID actorId, AccessLevel level, String key,
            String payloadHash, FeedbackDraft draft) {
        UUID id = UUID.randomUUID();
        var binding = QaEvidenceScope.bind(qa.orElseThrow(FeedbackFailure::unavailable), id, actorId, draft);
        String fingerprint = FeedbackDigests.sha256(binding.fingerprint());
        // The provider already wrote a binding. Even an identical replay must roll that write back.
        var existing = feedbacks.findByBusinessKey(actorId, fingerprint, draft.type());
        if (existing.isPresent()) {
            throw FeedbackFailure.qaDuplicate(existing.get());
        }
        Instant now = Instant.now();
        String label = draft.type() == FeedbackType.ANSWER_ERROR ? "问答回答" : "问答引用";
        var details = new SubmissionDetails(actorId, draft.targetId(), null, null, label, null,
                draft.type(), draft.description(), now);
        var feedback = FeedbackEntity.create(id, details, null, "ADMIN_QUEUE", fingerprint, key, payloadHash);
        feedback.qa = new QaSnapshot(binding);
        feedbacks.add(feedback);
        feedbacks.addEvent(FeedbackEventEntity.record(id, FeedbackEventEntity.Kind.SUBMITTED,
                targets.actor(actorId, FeedbackTargets.roleOf(level)), null, FeedbackStage.PENDING, null,
                feedback.revision(), now));
        return feedback.submissionReceipt();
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
                new SubmissionDetails(actorId, evidence.target(), evidence.label(), evidence.fileId(),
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
