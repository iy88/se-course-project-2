package io.github.iy88.project2.feedback;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire-level projections for the feedback API. Field names follow the published OpenAPI schema. */
public final class FeedbackViews {
    private FeedbackViews() {
    }

    public record AssignmentCandidate(UUID accountId, String displayName, String email) { }

    public record FeedbackAssignee(UUID id, String name, String role) { }

    public record FeedbackSubmitResult(UUID feedbackId, String stage, long revision, FeedbackAssignee assignee,
            String transferReason, boolean duplicate) { }

    public record FeedbackListItem(UUID feedbackId, String type, String stage, long revision, String targetType,
            String targetLabel, Instant updatedAt, FeedbackAssignee handler) { }

    public record FeedbackUserPage(List<FeedbackListItem> items, long total, int page, int size) { }

    public record FeedbackEvidenceSummary(long count, UUID versionId) { }

    public record FeedbackConclusion(String result, String basis, boolean needRevision, Instant recordedAt) { }

    public record FeedbackDispute(String reason, Instant disputedAt) { }

    public record FeedbackRevision(UUID versionId, String versionNote) { }

    public record FeedbackMaterialRevision(UUID materialId, FeedbackRevision currentAvailableVersion,
            FeedbackRevision candidateVersion, String auditOutcome, String visibleReasonSummary) { }

    public record FeedbackRelatedMaterial(UUID materialId, UUID materialVersionId) { }

    public sealed interface Evidence permits FeedbackEvidence, QuestionEvidence, AnswerEvidence, CitationEvidence {
        UUID versionId();

        List<FeedbackRelatedMaterial> relatedMaterials();
    }

    public record QuestionEvidence(UUID versionId, String targetType, UUID targetId, String label, UUID fileId,
            List<FeedbackRelatedMaterial> relatedMaterials, UUID questionVersionId, UUID answerVersionId,
            UUID citationId, String text) implements Evidence { }

    public record AnswerEvidence(UUID versionId, String targetType, UUID targetId, String label, UUID fileId,
            List<FeedbackRelatedMaterial> relatedMaterials, UUID questionVersionId, UUID answerVersionId,
            UUID citationId, String text) implements Evidence { }

    public record CitationEvidence(UUID versionId, String targetType, UUID targetId, String label, UUID fileId,
            List<FeedbackRelatedMaterial> relatedMaterials, UUID questionVersionId, UUID answerVersionId,
            UUID citationId, String text, Integer ordinal)
            implements Evidence { }

    public record FeedbackEvidence(UUID versionId, String targetType, UUID targetId, String label, UUID fileId,
            List<FeedbackRelatedMaterial> relatedMaterials, UUID questionVersionId, UUID answerVersionId,
            UUID citationId, String text) implements Evidence { }

    public sealed interface FeedbackDetail
            permits StudentFeedbackDetail, HandlerFeedbackDetail, AdminFeedbackDetail { }

    public record FeedbackSource(String titleSnapshot, String fileNameSnapshot, String courseTitleSnapshot,
            Integer ordinal, List<QaFeedbackEvidence.Locator> locators) { }

    public record FeedbackQuestion(UUID sessionId, String question, int answerVersion, String courseTitle,
            String sectionTitle, String materialTitle, List<FeedbackSource> citations) { }

    public record StudentFeedbackDetail(UUID feedbackId, String type, String stage, long revision, String targetType,
            FeedbackAssignee assignee, String transferReason, FeedbackConclusion conclusion,
            FeedbackEvidenceSummary evidenceSummary, UUID targetVersion, String description,
            List<FeedbackDispute> disputes, boolean canDispute, List<FeedbackMaterialRevision> materialRevisions,
            String targetLabel, List<String> coursePath, List<String> relatedMaterialTitles, FeedbackQuestion qaContext,
            FeedbackPendingTransfer pendingTransferRequest)
            implements FeedbackDetail { }

    public record HandlerFeedbackDetail(UUID feedbackId, String type, String stage, long revision, String targetType,
            FeedbackAssignee assignee, String transferReason, FeedbackConclusion conclusion,
            FeedbackEvidenceSummary evidenceSummary, UUID targetVersion, String description,
            List<FeedbackDispute> disputes, boolean canDispute, List<Evidence> evidence,
            FeedbackPendingTransfer pendingTransferRequest)
            implements FeedbackDetail { }

    public record AdminFeedbackDetail(UUID feedbackId, String type, String stage, long revision, String targetType,
            FeedbackAssignee assignee, String transferReason, FeedbackConclusion conclusion,
            FeedbackEvidenceSummary evidenceSummary) implements FeedbackDetail { }

    public record FeedbackPendingTransfer(UUID requestId, FeedbackAssignee requestedBy, Instant requestedAt,
            String reason) { }

    public record FeedbackInboxItem(UUID feedbackId, String type, String stage, String targetLabel,
            boolean hasAssignee, String transferReason, FeedbackPendingTransfer pendingTransferRequest,
            long revision, Instant submittedAt, Instant updatedAt) { }

    public record FeedbackInboxPage(List<FeedbackInboxItem> items, long total, int page, int size) { }

    public record FeedbackAssignmentResult(String stage, FeedbackAssignee assignee, long revision,
            String transferReason, FeedbackPendingTransfer pendingTransferRequest) { }

    public record FeedbackAccepted(String stage, FeedbackAssignee assignee, long revision, Instant acceptedAt) { }

    public record FeedbackConcluded(String stage, FeedbackConclusion conclusion, FeedbackAssignee handler) { }

    public record FeedbackDisputed(String stage, FeedbackAssignee assignee, long disputeCount) { }

    static FeedbackListItem listItem(FeedbackEntity feedback) {
        return new FeedbackListItem(feedback.id(), feedback.type().wireValue(), feedback.stage().wireValue(),
                feedback.revision(), feedback.type().targetWireValue(), feedback.targetLabel(),
                feedback.updatedAt(), feedback.handler());
    }

    static FeedbackInboxItem inboxItem(FeedbackEntity feedback, FeedbackPendingTransfer pendingTransfer) {
        return new FeedbackInboxItem(feedback.id(), feedback.type().wireValue(), feedback.stage().wireValue(),
                feedback.targetLabel(), feedback.assigneeId() != null, feedback.transferReason(), pendingTransfer,
                feedback.revision(), feedback.submittedAt(), feedback.updatedAt());
    }

    static List<FeedbackDispute> disputes(List<FeedbackEventEntity> events) {
        return events.stream().filter(event -> event.kind() == FeedbackEventEntity.Kind.DISPUTED)
                .map(FeedbackEventEntity::dispute).toList();
    }

    static FeedbackEvidenceSummary evidenceSummary(FeedbackEntity feedback, int relatedMaterialCount) {
        if (feedback.type().isQa()) {
            return new FeedbackEvidenceSummary(2L + feedback.qa.citationIds().size(), feedback.targetId());
        }
        UUID versionId = feedback.targetContentId() != null ? feedback.targetContentId() : feedback.targetId();
        return new FeedbackEvidenceSummary(1L + relatedMaterialCount, versionId);
    }
}
