package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One feedback record with the evidence snapshot fixed at submission. Handler, stage, conclusion,
 * and revision change only through the methods below so every change can be audited.
 */
@Entity
@Table(name = "feedback", schema = "public")
class FeedbackEntity {
    @Id
    private UUID feedbackId;

    @Column(name = "submitter_id")
    private UUID submitterId;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type")
    private FeedbackPorts.TargetType targetType;

    @Column(name = "target_id")
    private UUID targetId;

    @Column(name = "target_course_id")
    private UUID targetCourseId;

    @Column(name = "target_content_id")
    private UUID targetContentId;

    @Column(name = "target_label")
    private String targetLabel;

    @Column(name = "target_file_id")
    private UUID targetFileId;

    @Enumerated(EnumType.STRING)
    @Column(name = "feedback_type")
    private FeedbackType feedbackType;

    @Column(name = "feedback_description")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "feedback_stage")
    private FeedbackStage stage;

    @Column(name = "feedback_revision")
    private long revision;

    @Column(name = "assignee_id")
    private UUID assigneeId;

    @Column(name = "assignee_name")
    private String assigneeName;

    @Column(name = "assignee_role")
    private String assigneeRole;

    @Column(name = "transfer_reason")
    private String transferReason;

    @Column(name = "initial_assignee_id")
    private UUID initialAssigneeId;

    @Column(name = "initial_assignee_name")
    private String initialAssigneeName;

    @Column(name = "initial_assignee_role")
    private String initialAssigneeRole;

    @Column(name = "initial_transfer_reason")
    private String initialTransferReason;

    @Column(name = "concluded_by_id")
    private UUID concludedById;

    @Column(name = "concluded_by_name")
    private String concludedByName;

    @Column(name = "concluded_by_role")
    private String concludedByRole;

    @Column(name = "conclusion_result")
    private String conclusionResult;

    @Column(name = "conclusion_basis")
    private String conclusionBasis;

    @Column(name = "conclusion_need_revision")
    private boolean conclusionNeedRevision;

    @Column(name = "concluded_at")
    private Instant concludedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "evidence_fingerprint")
    private String evidenceFingerprint;

    @Column(name = "submission_idempotency_key")
    private String submissionIdempotencyKey;

    @Column(name = "submission_payload_hash")
    private String submissionPayloadHash;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    protected FeedbackEntity() {
    }

    static FeedbackEntity create(UUID feedbackId, Draft draft, FeedbackViews.FeedbackAssignee assignee,
            String transferReason, String evidenceFingerprint, String idempotencyKey, String payloadHash) {
        FeedbackEntity feedback = new FeedbackEntity();
        feedback.feedbackId = feedbackId;
        feedback.submitterId = draft.submitterId();
        feedback.targetType = draft.target().type();
        feedback.targetId = draft.target().targetId();
        feedback.targetCourseId = draft.target().courseId();
        feedback.targetContentId = draft.target().contentId();
        feedback.targetLabel = draft.label();
        feedback.targetFileId = draft.fileId();
        feedback.feedbackType = draft.type();
        feedback.description = draft.description();
        feedback.stage = FeedbackStage.PENDING;
        feedback.revision = 1;
        feedback.assigneeId = assignee == null ? null : assignee.id();
        feedback.assigneeName = assignee == null ? null : assignee.name();
        feedback.assigneeRole = assignee == null ? null : assignee.role();
        feedback.transferReason = transferReason;
        feedback.initialAssigneeId = feedback.assigneeId;
        feedback.initialAssigneeName = feedback.assigneeName;
        feedback.initialAssigneeRole = feedback.assigneeRole;
        feedback.initialTransferReason = transferReason;
        feedback.evidenceFingerprint = evidenceFingerprint;
        feedback.submissionIdempotencyKey = idempotencyKey;
        feedback.submissionPayloadHash = payloadHash;
        feedback.submittedAt = draft.submittedAt();
        feedback.updatedAt = draft.submittedAt();
        return feedback;
    }

    UUID id() {
        return feedbackId;
    }

    UUID submitterId() {
        return submitterId;
    }

    FeedbackType type() {
        return feedbackType;
    }

    FeedbackPorts.TargetType targetType() {
        return targetType;
    }

    UUID targetId() {
        return targetId;
    }

    UUID targetCourseId() {
        return targetCourseId;
    }

    UUID targetContentId() {
        return targetContentId;
    }

    String targetLabel() {
        return targetLabel;
    }

    UUID targetFileId() {
        return targetFileId;
    }

    String description() {
        return description;
    }

    FeedbackStage stage() {
        return stage;
    }

    long revision() {
        return revision;
    }

    UUID assigneeId() {
        return assigneeId;
    }

    String transferReason() {
        return transferReason;
    }

    Instant acceptedAt() {
        return acceptedAt;
    }

    Instant submittedAt() {
        return submittedAt;
    }

    Instant updatedAt() {
        return updatedAt;
    }

    String submissionIdempotencyKey() {
        return submissionIdempotencyKey;
    }

    String submissionPayloadHash() {
        return submissionPayloadHash;
    }

    FeedbackViews.FeedbackAssignee assignee() {
        return assignee(assigneeId, assigneeName, assigneeRole);
    }

    /** A concluded feedback keeps reporting the handler that recorded the conclusion. */
    FeedbackViews.FeedbackAssignee handler() {
        if (stage == FeedbackStage.REPLIED && concludedById != null) {
            return assignee(concludedById, concludedByName, concludedByRole);
        }
        return assignee();
    }

    FeedbackViews.FeedbackConclusion conclusion() {
        if (concludedAt == null) {
            return null;
        }
        return new FeedbackViews.FeedbackConclusion(conclusionResult, conclusionBasis, conclusionNeedRevision,
                concludedAt);
    }

    FeedbackViews.FeedbackSubmitResult submissionReceipt() {
        return new FeedbackViews.FeedbackSubmitResult(feedbackId, FeedbackStage.PENDING.wireValue(), 1,
                assignee(initialAssigneeId, initialAssigneeName, initialAssigneeRole), initialTransferReason, false);
    }

    void accept(Instant now) {
        if (stage != FeedbackStage.PENDING) {
            throw FeedbackFailure.stageConflict("反馈不在待处理阶段。");
        }
        stage = FeedbackStage.IN_PROGRESS;
        acceptedAt = now;
        touch(now);
    }

    void conclude(String result, String basis, boolean needRevision, FeedbackViews.FeedbackAssignee handler,
            Instant now) {
        if (stage != FeedbackStage.IN_PROGRESS) {
            throw FeedbackFailure.stageConflict("反馈不在处理中阶段。");
        }
        stage = FeedbackStage.REPLIED;
        conclusionResult = result;
        conclusionBasis = basis;
        conclusionNeedRevision = needRevision;
        concludedById = handler.id();
        concludedByName = handler.name();
        concludedByRole = handler.role();
        concludedAt = now;
        touch(now);
    }

    /**
     * A dispute reopens the feedback and returns it to the administrator pool: the previous
     * handler's answer is no longer the active owner of the case.
     */
    void dispute(Instant now) {
        if (stage != FeedbackStage.REPLIED) {
            throw new FeedbackFailure(409, "FEEDBACK_DISPUTE_NOT_ALLOWED", "当前阶段不可提出异议。");
        }
        stage = FeedbackStage.IN_PROGRESS;
        assign(null, "DISPUTE_ESCALATED", now);
    }

    void assign(FeedbackViews.FeedbackAssignee assignee, String reason, Instant now) {
        assigneeId = assignee == null ? null : assignee.id();
        assigneeName = assignee == null ? null : assignee.name();
        assigneeRole = assignee == null ? null : assignee.role();
        transferReason = reason == null || reason.isBlank() ? null : reason;
        touch(now);
    }

    /** Removes an ineligible handler while preserving the current stage and original conclusion. */
    void clearAssignee(String reason, Instant now) {
        if (stage == FeedbackStage.REPLIED) {
            throw FeedbackFailure.stageConflict("反馈已回复，不能清除处理人。");
        }
        assign(null, reason, now);
    }

    void requestTransfer(Instant now) {
        touch(now);
    }

    private void touch(Instant now) {
        revision++;
        updatedAt = now;
    }

    private static FeedbackViews.FeedbackAssignee assignee(UUID id, String name, String role) {
        return id == null ? null : new FeedbackViews.FeedbackAssignee(id, name, role);
    }

    record Draft(UUID submitterId, FeedbackPorts.Target target, String label, UUID fileId, FeedbackType type,
            String description, Instant submittedAt) { }
}
