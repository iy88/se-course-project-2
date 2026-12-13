package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read projections for the submitter list, feedback detail, inbox, and assignee avatar entry. */
@Service
public class FeedbackQueries {
    private final FeedbackRepository feedbacks;
    private final ObjectProvider<FeedbackPorts.MaterialRevisions> revisions;

    FeedbackQueries(FeedbackRepository feedbacks, ObjectProvider<FeedbackPorts.MaterialRevisions> revisions) {
        this.feedbacks = feedbacks;
        this.revisions = revisions;
    }

    @Transactional(readOnly = true)
    public FeedbackViews.FeedbackUserPage mine(UUID actorId, FeedbackStage stage, int page, int size) {
        long total = feedbacks.ownTotal(actorId, stage);
        List<FeedbackViews.FeedbackListItem> items = feedbacks.ownPage(actorId, stage, offset(page, size), size)
                .stream().map(FeedbackViews::listItem).toList();
        return new FeedbackViews.FeedbackUserPage(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public FeedbackViews.FeedbackInboxPage inbox(UUID actorId, AccessLevel accessLevel, FeedbackStage stage,
            boolean fallbackOnly, int page, int size) {
        if (accessLevel != AccessLevel.TEACHER && accessLevel != AccessLevel.ADMIN) {
            throw FeedbackFailure.forbidden();
        }
        if (stage == FeedbackStage.REPLIED) {
            throw new FeedbackFailure(400, "INVALID_REQUEST", "无效的阶段筛选。");
        }
        // Administrators see the whole pool; teachers only see feedback assigned to themselves.
        UUID assigneeFilter = accessLevel == AccessLevel.ADMIN ? null : actorId;
        long total = feedbacks.inboxTotal(assigneeFilter, stage, fallbackOnly);
        List<FeedbackEntity> pageItems = feedbacks.inboxPage(assigneeFilter, stage, fallbackOnly, offset(page, size),
                size);
        Map<UUID, FeedbackViews.FeedbackPendingTransfer> pending = pendingTransfers(pageItems);
        List<FeedbackViews.FeedbackInboxItem> items = pageItems.stream()
                .map(feedback -> FeedbackViews.inboxItem(feedback, pending.get(feedback.id()))).toList();
        return new FeedbackViews.FeedbackInboxPage(items, total, page, size);
    }

    @Transactional(readOnly = true)
    public FeedbackViews.FeedbackDetail detail(UUID actorId, AccessLevel accessLevel, UUID feedbackId) {
        FeedbackEntity feedback = feedbacks.find(feedbackId).orElseThrow(FeedbackFailure::notFound);
        if (feedback.submitterId().equals(actorId)) {
            return studentDetail(feedback);
        }
        if (feedback.assigneeId() != null && feedback.assigneeId().equals(actorId)) {
            return handlerDetail(feedback);
        }
        if (accessLevel == AccessLevel.ADMIN) {
            return adminDetail(feedback);
        }
        throw FeedbackFailure.notFound();
    }

    /**
     * The avatar entry re-runs the feedback object authorization. Signing a business avatar URL
     * belongs to the account avatar port, which this slice does not consume yet, so an authorized
     * caller currently learns that no avatar can be shown.
     */
    @Transactional(readOnly = true)
    public FeedbackViews.AvatarUrl assigneeAvatar(UUID actorId, AccessLevel accessLevel, UUID feedbackId) {
        FeedbackEntity feedback = feedbacks.find(feedbackId).orElseThrow(FeedbackFailure::notFound);
        boolean visible = feedback.submitterId().equals(actorId)
                || (feedback.assigneeId() != null && feedback.assigneeId().equals(actorId))
                || accessLevel == AccessLevel.ADMIN;
        if (!visible) {
            throw FeedbackFailure.notFound();
        }
        throw new FeedbackFailure(404, "FEEDBACK_ASSIGNEE_AVATAR_NOT_FOUND", "当前处理人没有可展示的头像。");
    }

    private FeedbackViews.StudentFeedbackDetail studentDetail(FeedbackEntity feedback) {
        List<FeedbackViews.FeedbackRelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id());
        return new FeedbackViews.StudentFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), FeedbackType.wire(feedback.targetType()),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materials.size()), feedback.targetContentId(),
                feedback.description(), FeedbackViews.disputes(feedbacks.events(feedback.id())),
                feedback.stage() == FeedbackStage.REPLIED, materialRevisions(feedback.id(), materials));
    }

    private FeedbackViews.HandlerFeedbackDetail handlerDetail(FeedbackEntity feedback) {
        List<FeedbackViews.FeedbackRelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id());
        var evidence = new FeedbackViews.FeedbackEvidence(feedback.targetContentId(),
                FeedbackType.wire(feedback.targetType()), feedback.targetId(), feedback.targetLabel(),
                feedback.targetFileId(), materials);
        return new FeedbackViews.HandlerFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), FeedbackType.wire(feedback.targetType()),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materials.size()), feedback.targetContentId(),
                feedback.description(), FeedbackViews.disputes(feedbacks.events(feedback.id())),
                feedback.stage() == FeedbackStage.REPLIED, List.of(evidence));
    }

    private FeedbackViews.AdminFeedbackDetail adminDetail(FeedbackEntity feedback) {
        int materialCount = feedbacks.relatedMaterials(feedback.id()).size();
        return new FeedbackViews.AdminFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), FeedbackType.wire(feedback.targetType()),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materialCount));
    }

    private List<FeedbackViews.FeedbackMaterialRevision> materialRevisions(UUID feedbackId,
            List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        if (materials.isEmpty()) {
            return List.of();
        }
        FeedbackPorts.MaterialRevisions port = revisions.getIfAvailable();
        if (port == null) {
            return List.of();
        }
        List<UUID> materialIds = materials.stream().map(FeedbackViews.FeedbackRelatedMaterial::materialId).toList();
        try {
            return port.studentVisibleRevisions(feedbackId, materialIds).stream()
                    .map(FeedbackQueries::materialRevision).toList();
        } catch (RuntimeException unavailable) {
            throw FeedbackFailure.unavailable();
        }
    }

    private Map<UUID, FeedbackViews.FeedbackPendingTransfer> pendingTransfers(List<FeedbackEntity> pageItems) {
        if (pageItems.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = pageItems.stream().map(FeedbackEntity::id).toList();
        Map<UUID, FeedbackViews.FeedbackPendingTransfer> pending = new HashMap<>();
        for (FeedbackTransferRequestEntity request : feedbacks.openTransferRequests(ids)) {
            pending.putIfAbsent(request.feedbackId(), request.view());
        }
        return pending;
    }

    private static FeedbackViews.FeedbackMaterialRevision materialRevision(FeedbackPorts.MaterialRevision revision) {
        return new FeedbackViews.FeedbackMaterialRevision(revision.materialId(), revision(revision.currentAvailableVersion()),
                revision(revision.candidateVersion()), revision.auditOutcome(), revision.visibleReasonSummary());
    }

    private static FeedbackViews.FeedbackRevision revision(FeedbackPorts.Revision revision) {
        return revision == null ? null : new FeedbackViews.FeedbackRevision(revision.versionId(),
                revision.versionNote());
    }

    private static long offset(int page, int size) {
        return (page - 1L) * size;
    }
}
