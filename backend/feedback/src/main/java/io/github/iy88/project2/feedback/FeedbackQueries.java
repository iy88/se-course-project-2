package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read projections for the submitter list, feedback detail, and inbox. */
@Service
public class FeedbackQueries {
    private final FeedbackRepository feedbacks;
    private final FeedbackPorts.MaterialRevisions revisions;
    private final Optional<QaFeedbackEvidence> qa;
    private final QaEvidenceScope qaScope;
    private final FeedbackPorts.TargetDescriptions descriptions;

    FeedbackQueries(FeedbackRepository feedbacks, FeedbackPorts.MaterialRevisions revisions,
            Optional<QaFeedbackEvidence> qa, QaEvidenceScope qaScope, FeedbackPorts.TargetDescriptions descriptions) {
        this.descriptions = descriptions;
        this.qa = qa;
        this.qaScope = qaScope;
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
            int page, int size) {
        if (accessLevel != AccessLevel.TEACHER && accessLevel != AccessLevel.ADMIN) {
            throw FeedbackFailure.forbidden();
        }
        if (stage == FeedbackStage.REPLIED) {
            throw new FeedbackFailure(400, "INVALID_REQUEST", "无效的阶段筛选。");
        }
        // Administrators see the whole pool; teachers only see feedback assigned to themselves.
        UUID assigneeFilter = accessLevel == AccessLevel.ADMIN ? null : actorId;
        long total = feedbacks.inboxTotal(assigneeFilter, stage);
        List<FeedbackEntity> pageItems = feedbacks.inboxPage(assigneeFilter, stage, offset(page, size), size);
        Map<UUID, FeedbackViews.FeedbackPendingTransfer> pending = pendingTransfers(pageItems);
        List<FeedbackViews.FeedbackInboxItem> items = pageItems.stream()
                .map(feedback -> FeedbackViews.inboxItem(feedback, pending.get(feedback.id()))).toList();
        return new FeedbackViews.FeedbackInboxPage(items, total, page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FeedbackViews.FeedbackDetail detail(UUID actorId, AccessLevel accessLevel, UUID feedbackId) {
        FeedbackEntity feedback = feedbacks.find(feedbackId).orElseThrow(FeedbackFailure::notFound);
        if (feedback.submitterId().equals(actorId)) {
            return studentDetail(feedback);
        }
        if (feedback.assigneeId() != null && feedback.assigneeId().equals(actorId)) {
            if (feedback.type().isQa() && (accessLevel != AccessLevel.ADMIN || !qaScope.allows(feedback, actorId))) {
                throw FeedbackFailure.notFound();
            }
            return handlerDetail(feedback);
        }
        if (accessLevel == AccessLevel.ADMIN) {
            return adminDetail(feedback);
        }
        throw FeedbackFailure.notFound();
    }

    private FeedbackViews.StudentFeedbackDetail studentDetail(FeedbackEntity feedback) {
        List<FeedbackViews.FeedbackRelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id());
        var target = feedback.type().isQa() ? new FeedbackPorts.TargetDescription(List.of(), List.of())
                : descriptions.describe(new FeedbackPorts.Target(feedback.targetType(), feedback.targetId(),
                        feedback.targetCourseId(), feedback.targetContentId()),
                        materials.stream().map(FeedbackViews.FeedbackRelatedMaterial::materialId).toList());
        return new FeedbackViews.StudentFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), feedback.type().targetWireValue(),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materials.size()), targetVersion(feedback),
                feedback.description(), FeedbackViews.disputes(feedbacks.events(feedback.id())),
                feedback.stage() == FeedbackStage.REPLIED, materialRevisions(feedback, materials),
                feedback.targetLabel(), target.coursePath(), target.relatedMaterialTitles(), ownerContext(feedback),
                feedback.submitterId().equals(feedback.assigneeId())
                        ? pendingTransfers(List.of(feedback)).get(feedback.id()) : null);
    }

    private FeedbackViews.FeedbackQuestion ownerContext(FeedbackEntity feedback) {
        if (!feedback.type().isQa() || feedback.qa == null) {
            return null;
        }
        return qa.map(port -> port.ownerContext(feedback.id(), feedback.submitterId(),
                feedback.qa.questionVersionId(), feedback.qa.answerVersionId(), feedback.qa.citationIds(),
                feedback.qa.materialIds())).orElse(null);
    }

    private FeedbackViews.HandlerFeedbackDetail handlerDetail(FeedbackEntity feedback) {
        List<FeedbackViews.FeedbackRelatedMaterial> materials = feedbacks.relatedMaterials(feedback.id());
        List<FeedbackViews.Evidence> evidence = feedback.type().isQa()
                ? QaEvidenceScope.read(qa.orElseThrow(FeedbackFailure::unavailable), feedback)
                : List.of(new FeedbackViews.FeedbackEvidence(targetVersion(feedback), feedback.type().targetWireValue(),
                        feedback.targetId(), feedback.targetLabel(), feedback.targetFileId(), materials,
                        null, null, null, null));
        return new FeedbackViews.HandlerFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), feedback.type().targetWireValue(),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materials.size()), targetVersion(feedback),
                feedback.description(), FeedbackViews.disputes(feedbacks.events(feedback.id())),
                false, evidence,
                pendingTransfers(List.of(feedback)).get(feedback.id()));
    }

    private static UUID targetVersion(FeedbackEntity feedback) {
        return feedback.targetContentId() != null ? feedback.targetContentId() : feedback.targetId();
    }

    private FeedbackViews.AdminFeedbackDetail adminDetail(FeedbackEntity feedback) {
        int materialCount = feedbacks.relatedMaterials(feedback.id()).size();
        return new FeedbackViews.AdminFeedbackDetail(feedback.id(), feedback.type().wireValue(),
                feedback.stage().wireValue(), feedback.revision(), feedback.type().targetWireValue(),
                feedback.assignee(), feedback.transferReason(), feedback.conclusion(),
                FeedbackViews.evidenceSummary(feedback, materialCount));
    }

    private List<FeedbackViews.FeedbackMaterialRevision> materialRevisions(FeedbackEntity feedback,
            List<FeedbackViews.FeedbackRelatedMaterial> materials) {
        List<UUID> materialIds = feedback.type().isQa() ? feedback.qa.materialIds()
                : materials.stream().map(FeedbackViews.FeedbackRelatedMaterial::materialId).toList();
        if (materialIds.isEmpty()) {
            return List.of();
        }
        try {
            return revisions.studentVisibleRevisions(feedback.id(), materialIds).stream()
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
