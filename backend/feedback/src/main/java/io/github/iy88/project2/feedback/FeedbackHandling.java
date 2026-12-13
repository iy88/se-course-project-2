package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Processing actions: acceptance, conclusion, dispute, and reassignment. */
@Service
public class FeedbackHandling {
    private static final int REASON_MAX_LENGTH = 1000;
    private static final int CONCLUSION_MAX_LENGTH = 2000;

    private final FeedbackRepository feedbacks;
    private final FeedbackTargets targets;

    FeedbackHandling(FeedbackRepository feedbacks, FeedbackTargets targets) {
        this.feedbacks = feedbacks;
        this.targets = targets;
    }

    @Transactional
    public FeedbackViews.FeedbackAccepted accept(UUID actorId, AccessLevel accessLevel, UUID feedbackId,
            Long expectedRevision) {
        FeedbackEntity feedback = locked(feedbackId);
        requireAssignee(feedback, actorId);
        if (expectedRevision != null) {
            requireRevision(feedback, expectedRevision);
        }
        Instant now = Instant.now();
        FeedbackStage from = feedback.stage();
        feedback.accept(now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ACCEPTED,
                targets.actor(actorId, FeedbackTargets.roleOf(accessLevel)), from, null, feedback.revision(), now));
        return new FeedbackViews.FeedbackAccepted(feedback.stage().wireValue(), feedback.assignee(),
                feedback.revision(), feedback.acceptedAt());
    }

    @Transactional
    public FeedbackViews.FeedbackConcluded conclude(UUID actorId, AccessLevel accessLevel, UUID feedbackId,
            FeedbackCommands.Conclusion command) {
        FeedbackEntity feedback = locked(feedbackId);
        requireAssignee(feedback, actorId);
        if (command == null) {
            throw FeedbackFailure.input("result");
        }
        String result = requiredText(command.result(), "result", CONCLUSION_MAX_LENGTH);
        String basis = requiredText(command.basis(), "basis", CONCLUSION_MAX_LENGTH);
        if (command.needRevision() == null) {
            throw FeedbackFailure.input("needRevision");
        }
        requireRevision(feedback, command.expectedRevision());
        Instant now = Instant.now();
        FeedbackStage from = feedback.stage();
        FeedbackViews.FeedbackAssignee handler = feedback.assignee();
        feedback.conclude(result, basis, command.needRevision(), handler, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.CONCLUDED, handler, from, null,
                feedback.revision(), now));
        return new FeedbackViews.FeedbackConcluded(feedback.stage().wireValue(), feedback.conclusion(),
                feedback.handler());
    }

    @Transactional
    public FeedbackViews.FeedbackDisputed dispute(UUID actorId, AccessLevel accessLevel, UUID feedbackId,
            FeedbackCommands.Dispute command) {
        FeedbackEntity feedback = locked(feedbackId);
        if (!feedback.submitterId().equals(actorId)) {
            throw FeedbackFailure.notFound();
        }
        String reason = requiredText(command == null ? null : command.reason(), "reason", REASON_MAX_LENGTH);
        Instant now = Instant.now();
        FeedbackStage from = feedback.stage();
        feedback.dispute(now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.DISPUTED,
                targets.actor(actorId, FeedbackTargets.roleOf(accessLevel)), from, reason, feedback.revision(), now));
        return new FeedbackViews.FeedbackDisputed(feedback.stage().wireValue(), feedback.assignee(),
                feedbacks.disputeCount(feedbackId));
    }

    @Transactional
    public FeedbackViews.FeedbackAssignmentResult assign(UUID actorId, AccessLevel accessLevel, UUID feedbackId,
            FeedbackCommands.Assignment command) {
        FeedbackEntity feedback = locked(feedbackId);
        if (command == null) {
            throw FeedbackFailure.input("action");
        }
        FeedbackAssignmentAction action = FeedbackAssignmentAction.parse(command.action());
        String reason = requiredText(command.reason(), "reason", REASON_MAX_LENGTH);
        requireRevision(feedback, command.expectedRevision());
        if (action != FeedbackAssignmentAction.REASSIGN && command.assigneeId() != null) {
            throw FeedbackFailure.input("assigneeId");
        }
        Instant now = Instant.now();
        return switch (action) {
            case REQUEST_TRANSFER -> requestTransfer(feedback, actorId, reason, now);
            case TAKE_OVER -> takeOver(feedback, actorId, accessLevel, reason, now);
            case REASSIGN -> reassign(feedback, actorId, accessLevel, command.assigneeId(), reason, now);
        };
    }

    private FeedbackViews.FeedbackAssignmentResult requestTransfer(FeedbackEntity feedback, UUID actorId,
            String reason, Instant now) {
        requireAssignee(feedback, actorId);
        if (feedback.stage() == FeedbackStage.REPLIED) {
            throw transferConflict("已回复的反馈不能发起移交。");
        }
        if (!feedbacks.openTransferRequests(feedback.id()).isEmpty()) {
            throw transferConflict("该反馈已有待处理的移交申请。");
        }
        FeedbackViews.FeedbackAssignee requester = feedback.assignee();
        var request = FeedbackTransferRequestEntity.open(feedback.id(), requester, reason, now);
        feedbacks.addTransferRequest(request);
        FeedbackStage from = feedback.stage();
        feedback.requestTransfer(now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.TRANSFER_REQUESTED, requester, from, reason,
                feedback.revision(), now));
        return result(feedback, request.view());
    }

    private FeedbackViews.FeedbackAssignmentResult takeOver(FeedbackEntity feedback, UUID actorId,
            AccessLevel accessLevel, String reason, Instant now) {
        requireAdministrator(accessLevel);
        closeTransferRequests(feedback.id(), actorId, "TAKEN_OVER", now);
        FeedbackViews.FeedbackAssignee assignee = targets.administrator(actorId);
        FeedbackStage from = feedback.stage();
        feedback.assign(assignee, reason, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ASSIGNED, assignee, from, reason,
                feedback.revision(), now));
        return result(feedback, null);
    }

    private FeedbackViews.FeedbackAssignmentResult reassign(FeedbackEntity feedback, UUID actorId,
            AccessLevel accessLevel, UUID assigneeId, String reason, Instant now) {
        requireAdministrator(accessLevel);
        if (assigneeId == null) {
            throw FeedbackFailure.input("assigneeId");
        }
        List<FeedbackPorts.RelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id()).stream()
                .map(material -> new FeedbackPorts.RelatedMaterial(material.materialId(), material.materialVersionId()))
                .toList();
        FeedbackPorts.Evidence evidence = targets.resolve(actorId, feedback.type(), feedback.targetId(),
                feedback.targetCourseId(), feedback.targetContentId(), materials);
        if (!targets.isCurrentMaintainer(evidence, assigneeId)) {
            throw new FeedbackFailure(409, "FEEDBACK_ASSIGNEE_INELIGIBLE", "目标处理方不是当前合格维护人。",
                    Map.of("assigneeId", assigneeId));
        }
        closeTransferRequests(feedback.id(), actorId, "REASSIGNED", now);
        FeedbackViews.FeedbackAssignee assignee = targets.actor(assigneeId, "teacher");
        FeedbackStage from = feedback.stage();
        feedback.assign(assignee, reason, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ASSIGNED, assignee, from, reason,
                feedback.revision(), now));
        return result(feedback, null);
    }

    private static FeedbackViews.FeedbackAssignmentResult result(FeedbackEntity feedback,
            FeedbackViews.FeedbackPendingTransfer pendingTransfer) {
        return new FeedbackViews.FeedbackAssignmentResult(feedback.stage().wireValue(), feedback.assignee(),
                feedback.revision(), feedback.transferReason(), pendingTransfer);
    }

    private void closeTransferRequests(UUID feedbackId, UUID actorId, String outcome, Instant now) {
        feedbacks.openTransferRequests(feedbackId).forEach(request -> request.close(actorId, outcome, now));
    }

    private FeedbackEntity locked(UUID feedbackId) {
        return feedbacks.findForUpdate(feedbackId).orElseThrow(FeedbackFailure::notFound);
    }

    private static FeedbackEventEntity event(FeedbackEntity feedback, FeedbackEventEntity.Kind kind,
            FeedbackViews.FeedbackAssignee actor, FeedbackStage from, String note, long revision, Instant now) {
        return FeedbackEventEntity.record(feedback.id(), kind, actor, from, feedback.stage(), note, revision, now);
    }

    private static void requireAssignee(FeedbackEntity feedback, UUID actorId) {
        if (feedback.assigneeId() == null || !feedback.assigneeId().equals(actorId)) {
            throw FeedbackFailure.forbidden();
        }
    }

    private static void requireAdministrator(AccessLevel accessLevel) {
        if (accessLevel != AccessLevel.ADMIN) {
            throw FeedbackFailure.forbidden();
        }
    }

    private static void requireRevision(FeedbackEntity feedback, Long expectedRevision) {
        if (expectedRevision == null || expectedRevision < 1) {
            throw FeedbackFailure.input("expectedRevision");
        }
        if (feedback.revision() != expectedRevision) {
            throw FeedbackFailure.revisionConflict(feedback.revision());
        }
    }

    private static String requiredText(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.length() > maxLength) {
            throw FeedbackFailure.input(field);
        }
        return value;
    }

    private static FeedbackFailure transferConflict(String message) {
        return new FeedbackFailure(409, "FEEDBACK_TRANSFER_CONFLICT", message);
    }
}
