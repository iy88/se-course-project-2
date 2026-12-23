package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationEvents;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private final FeedbackNotifications notifications;
    private final FeedbackEligibility eligibility;

    FeedbackHandling(FeedbackRepository feedbacks, FeedbackTargets targets,
            NotificationRegistration registration, ActiveAdministratorReader administrators,
            FeedbackEligibility eligibility) {
        this.feedbacks = feedbacks;
        this.targets = targets;
        this.notifications = new FeedbackNotifications(registration, administrators);
        this.eligibility = eligibility;
    }

    @Transactional
    public FeedbackViews.FeedbackAccepted accept(UUID actorId, AccessLevel accessLevel, UUID feedbackId,
            Long expectedRevision) {
        FeedbackEntity feedback = locked(feedbackId);
        requireQaAdministrator(feedback, actorId, accessLevel);
        requireActiveAssignee(feedback, actorId);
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
        requireQaAdministrator(feedback, actorId, accessLevel);
        requireActiveAssignee(feedback, actorId);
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
        notifications.toAccount(feedback.id(), "conclusion:" + feedback.revision(),
                NotificationEvents.FEEDBACK_REPLIED, now, feedback.submitterId());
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
        notifications.toAdministrators(feedback.id(), "dispute:" + feedback.revision(),
                NotificationEvents.FEEDBACK_DISPUTED, now);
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
        requireQaAdministrator(feedback, actorId, accessLevel);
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
        requireActiveAssignee(feedback, actorId);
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
        notifications.toAdministrators(feedback.id(), "assignment:" + feedback.revision(),
                NotificationEvents.FEEDBACK_TRANSFER_REQUESTED, now);
        return result(feedback, request.view());
    }

    /**
     * Re-checks unfinished feedback assigned to an account whose eligibility or maintainer relation
     * changed. The caller owns the source transaction; an ineligible handler falls back to the
     * administrator queue, keeps the stage, records history and notifies an administrator snapshot once.
     */
    @Transactional
    public int reevaluateAssigneeEligibility(UUID accountId, Instant occurredAt) {
        if (accountId == null) {
            return 0;
        }
        List<FeedbackEntity> candidates = feedbacks.findUnrepliedByAssigneeForUpdate(accountId);
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        Instant now = occurredAt == null ? Instant.now() : occurredAt;
        int changed = 0;
        for (FeedbackEntity feedback : candidates) {
            if (feedback.stage() == FeedbackStage.REPLIED || !accountId.equals(feedback.assigneeId())) {
                continue;
            }
            if (assigneeStillEligible(feedback, accountId)) {
                continue;
            }
            fallbackIneligibleAssignee(feedback, accountId, now);
            changed++;
        }
        return changed;
    }

    /** Lists unfinished feedback currently assigned to the account for durable identity handoff. */
    @Transactional(readOnly = true)
    public List<UUID> identityChangeFeedbackIds(UUID accountId) {
        if (accountId == null) {
            return List.of();
        }
        return feedbacks.findUnrepliedIdsByAssignee(accountId);
    }

    /**
     * Re-checks one feedback under its owning row lock. Current assignment, stage, eligibility and
     * maintainer relationship are read inside the caller's object transaction.
     */
    @Transactional
    public boolean reevaluateIdentityChangeFeedback(UUID feedbackId, UUID accountId, Instant occurredAt) {
        if (feedbackId == null || accountId == null) {
            return false;
        }
        FeedbackEntity feedback = feedbacks.findForUpdate(feedbackId).orElse(null);
        if (feedback == null || feedback.stage() == FeedbackStage.REPLIED
                || !accountId.equals(feedback.assigneeId())) {
            return false;
        }
        Instant now = occurredAt == null ? Instant.now() : occurredAt;
        if (assigneeStillEligible(feedback, accountId)) {
            return false;
        }
        fallbackIneligibleAssignee(feedback, accountId, now);
        return true;
    }

    private void fallbackIneligibleAssignee(FeedbackEntity feedback, UUID accountId, Instant now) {
        FeedbackViews.FeedbackAssignee previous = feedback.assignee();
        FeedbackStage stage = feedback.stage();
        closeTransferRequests(feedback.id(), accountId, "REASSIGNED", now);
        feedback.clearAssignee(FeedbackSubmissions.NO_MAINTAINER, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ASSIGNED, previous, stage,
                FeedbackSubmissions.NO_MAINTAINER, feedback.revision(), now));
        notifications.toAdministrators(feedback.id(), "assignment:" + feedback.revision(),
                NotificationEvents.FEEDBACK_ADMIN_FALLBACK, now);
    }

    private boolean assigneeStillEligible(FeedbackEntity feedback, UUID accountId) {
        if (!eligibleHandler(accountId)) {
            return false;
        }
        FeedbackViews.FeedbackAssignee assignee = feedback.assignee();
        if (assignee != null && "admin".equalsIgnoreCase(assignee.role())) {
            return notifications.activeAdministratorIds().contains(accountId);
        }
        try {
            return targets.isCurrentMaintainer(assignmentEvidence(feedback, feedback.submitterId()), accountId);
        } catch (FeedbackFailure failure) {
            if ("FEEDBACK_TARGET_NOT_FOUND".equals(failure.code())) {
                return false;
            }
            throw failure;
        }
    }

    private FeedbackViews.FeedbackAssignmentResult takeOver(FeedbackEntity feedback, UUID actorId,
            AccessLevel accessLevel, String reason, Instant now) {
        requireAdministrator(accessLevel);
        closeTransferRequests(feedback.id(), actorId, "TAKEN_OVER", now);
        FeedbackViews.FeedbackAssignee assignee = targets.administrator(actorId);
        FeedbackStage from = feedback.stage();
        UUID previousAssignee = feedback.assigneeId();
        feedback.assign(assignee, reason, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ASSIGNED, assignee, from, reason,
                feedback.revision(), now));
        if (!Objects.equals(previousAssignee, assignee.id())) {
            notifications.toAccount(feedback.id(), "assignment:" + feedback.revision(),
                    NotificationEvents.FEEDBACK_ASSIGNED, now, assignee.id());
        }
        return result(feedback, null);
    }

    private FeedbackViews.FeedbackAssignmentResult reassign(FeedbackEntity feedback, UUID actorId,
            AccessLevel accessLevel, UUID assigneeId, String reason, Instant now) {
        requireAdministrator(accessLevel);
        if (assigneeId == null) {
            throw FeedbackFailure.input("assigneeId");
        }
        FeedbackViews.FeedbackAssignee assignee = resolveAssignee(feedback, actorId, assigneeId);
        closeTransferRequests(feedback.id(), actorId, "REASSIGNED", now);
        FeedbackStage from = feedback.stage();
        UUID previousAssignee = feedback.assigneeId();
        feedback.assign(assignee, reason, now);
        feedbacks.addEvent(event(feedback, FeedbackEventEntity.Kind.ASSIGNED, assignee, from, reason,
                feedback.revision(), now));
        if (!Objects.equals(previousAssignee, assigneeId)) {
            notifications.toAccount(feedback.id(), "assignment:" + feedback.revision(),
                    NotificationEvents.FEEDBACK_ASSIGNED, now, assigneeId);
        }
        return result(feedback, null);
    }

    @Transactional(readOnly = true)
    public List<FeedbackViews.AssignmentCandidate> assignmentCandidates(UUID actorId, AccessLevel accessLevel,
            UUID feedbackId) {
        requireAdministrator(accessLevel);
        FeedbackEntity feedback = feedbacks.find(feedbackId).orElseThrow(FeedbackFailure::notFound);
        if (feedback.type().isQa()) {
            return List.of();
        }
        List<UUID> ids = assignmentEvidence(feedback, actorId).currentMaintainerIds();
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(Objects::nonNull).distinct()
                .filter(this::eligibleHandler)
                .map(targets::candidate).flatMap(java.util.Optional::stream)
                .sorted(java.util.Comparator.comparing(FeedbackViews.AssignmentCandidate::email)).toList();
    }

    private FeedbackPorts.Evidence assignmentEvidence(FeedbackEntity feedback, UUID actorId) {
        List<FeedbackPorts.RelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id()).stream()
                .map(material -> new FeedbackPorts.RelatedMaterial(material.materialId(), material.materialVersionId()))
                .toList();
        return targets.resolve(actorId, feedback.type(), feedback.targetId(),
                feedback.targetCourseId(), feedback.targetContentId(), materials);
    }

    private FeedbackViews.FeedbackAssignee resolveAssignee(FeedbackEntity feedback, UUID actorId, UUID assigneeId) {
        if (feedback.type().isQa()) {
            if (!notifications.activeAdministratorIds().contains(assigneeId)) {
                throw new FeedbackFailure(409, "FB-4409", "请选择有效的管理员。");
            }
            return targets.administrator(assigneeId);
        }
        if (!targets.isCurrentMaintainer(assignmentEvidence(feedback, actorId), assigneeId)
                || !eligibleHandler(assigneeId)) {
            throw new FeedbackFailure(409, "FEEDBACK_ASSIGNEE_INELIGIBLE", "目标处理方不是当前合格维护人。",
                    Map.of("assigneeId", assigneeId));
        }
        return targets.actor(assigneeId, "teacher");
    }

    private void requireQaAdministrator(FeedbackEntity feedback, UUID actorId, AccessLevel accessLevel) {
        if (feedback.type().isQa() && (accessLevel != AccessLevel.ADMIN
                || !notifications.activeAdministratorIds().contains(actorId))) {
            throw FeedbackFailure.forbidden();
        }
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

    private void requireActiveAssignee(FeedbackEntity feedback, UUID actorId) {
        requireAssignee(feedback, actorId);
        if (!eligibleHandler(actorId)) {
            throw FeedbackFailure.forbidden();
        }
    }

    private boolean eligibleHandler(UUID accountId) {
        try {
            return eligibility.eligibleHandler(accountId);
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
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
