package io.github.iy88.project2.course;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Wire projections for the I02-01 authoring, review and read endpoints. */
public final class CourseViews {
    private CourseViews() {
    }

    public record CreatedCourseDraft(UUID courseId, long draftRevision) { }

    public record MaterialUploadTicket(UUID fileId, String fileName, UUID uploadId, String putUrl,
            Map<String, String> requiredHeaders, Instant expiresAt) { }

    public record CreatedDraftMaterial(UUID materialId, UUID versionId, MaterialUploadTicket upload) { }

    public record CourseAuthoringRow(UUID courseId, String name, long draftRevision, UUID publishedContentId,
            UUID openReviewRequestId, Instant updatedAt) { }

    public record CourseAuthoringPage(List<CourseAuthoringRow> items, int page, int size, long total) { }

    public record AdminCourseRow(UUID courseId, String name, List<MaintainerContact> maintainers,
            String publicationState, String reviewStatus, Instant updatedAt) { }

    public record AdminCoursePage(List<AdminCourseRow> items, int page, int size, long total) { }

    public record MaintainerContact(UUID accountId, String displayName, String email) { }

    public record AccountSummary(UUID accountId, String displayName) { }

    public record CourseDraftView(UUID courseId, UUID contentId, String name, String intro, String cover,
            long draftRevision, List<MaintainerContact> maintainers, List<DraftChapterView> chapters,
            List<DraftBindingView> bindings, List<DraftMaterialView> materials, PublishedInfo published,
            boolean previouslyPublished,
            OpenReviewInfo openReviewRequest, PendingOfflineInfo pendingOfflineRequest,
            PublicationInfo publication, List<PracticeViews.Draft> practices) { }

    public record DraftMaterialView(UUID materialId, String materialName, UUID logicalFileId, String fileName,
            String mediaType, UUID availableVersionId, Integer availableVersionNo, UUID targetVersionId,
            Integer targetVersionNo, String targetVersionStatus, UUID targetFileId,
            String targetFileUploadState, String targetFileExtractionState, boolean bindable,
            boolean maintainedByActor, boolean shared, boolean waitingForTargetVersion, boolean inCurrentReview) { }

    public record PublishedInfo(UUID publishedContentId, Instant publishedAt) { }

    public record PublicationInfo(UUID candidateContentId, String status, String failureCode, long attempt) { }

    public record OpenReviewInfo(UUID requestId, String type, long targetRevision, Instant submittedAt) { }

    public record PendingOfflineInfo(UUID requestId, Instant submittedAt) { }

    public record DraftChapterView(UUID chapterId, int seq, String title, List<DraftSectionView> sections) { }

    public record DraftSectionView(UUID sectionId, int seq, String title, int bindingCount) { }

    public record DraftBindingView(UUID bindingId, String targetType, UUID targetId, UUID materialId,
            String materialName, boolean materialOpenable) { }

    public record DraftRevision(long draftRevision) { }

    public record DraftStructureView(long draftRevision, List<DraftChapterNode> chapters) { }

    public record DraftChapterNode(UUID chapterId, int seq, String title, List<DraftSectionNode> sections) { }

    public record DraftSectionNode(UUID sectionId, int seq, String title) { }

    public record DraftBindingsView(long draftRevision, List<DraftBindingInput> bindings) { }

    public record DraftBindingInput(String targetType, UUID targetId, UUID materialId) { }

    public record DraftSectionBody(long draftRevision, String bodyMarkdown, List<SectionReferenceView> references) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SectionReferenceView(UUID referenceId, UUID logicalFileId, String displayMode,
            String materialName, UUID materialVersionId) {
        public SectionReferenceView(UUID referenceId, UUID logicalFileId, String displayMode,
                String materialName) {
            this(referenceId, logicalFileId, displayMode, materialName, null);
        }
    }

    public record TaxonomyView(long draftRevision, TaxonomyEntry category, List<TaxonomyEntry> tags,
            RenameInput renameCategory, List<RenameInput> renameTags) { }

    public record TaxonomyEntry(UUID id, String name, String status, long directoryRevision, int sortOrder) { }

    public record RenameInput(UUID directoryId, long expectedDirectoryRevision, String name) { }

    public record TaxonomyPage(List<TaxonomyEntry> items, int page, int size, long total) { }

    public record ReviewRequestView(UUID requestId, UUID courseId, String courseName, String type, String status,
            Long targetRevision, AccountSummary applicant, AccountSummary reviewer, String reason,
            boolean requireModification, String modificationRequirement, UUID maintenanceItemId, Instant submittedAt,
            Instant decidedAt, UUID publishedContentId, UUID snapshotId, List<Precheck> precheck,
            boolean jointReview, String publicationProgress) { }

    public record Precheck(String code, String message, String failureCode) {
        public Precheck(String code, String message) {
            this(code, message, null);
        }
    }

    public record ReviewQueuePage(List<ReviewRequestView> items, int page, int size, long total) { }

    public record FrozenReviewDetails(ReviewRequestView request, FrozenCandidate candidate, SnapshotDetails previous,
            TaxonomyView taxonomy, List<FrozenReviewMaterial> attachedMaterials) { }

    public record FrozenReviewMaterial(UUID materialId, UUID materialVersionId, UUID materialFileId,
            String materialName, int versionNo, String fileName, String mediaType, long sizeBytes,
            String materialUploadState, String materialExtractionState, String materialVersionStatus,
            String previewPath) { }

    public record FrozenCandidate(FrozenContent content, List<SnapshotBinding> bindings) { }

    public record FrozenContent(String name, String intro, String cover, List<SnapshotChapter> chapters,
            List<SnapshotSection> sections, List<PracticeViews.Draft> practices) { }

    public record SnapshotChapter(UUID chapterId, int seq, String title) { }

    public record SnapshotSection(UUID sectionId, UUID chapterId, String title, int seq, String bodyMarkdown,
            List<SectionReferenceView> references) { }

    public record SnapshotSummary(UUID snapshotId, String event, boolean publishedFlag, Instant takenAt) { }

    public record SnapshotPage(List<SnapshotSummary> items, int page, int size, long total) { }

    public record SnapshotDetails(UUID snapshotId, String event, boolean publishedFlag, Instant takenAt,
            FrozenContent content, List<SnapshotBinding> bindings, TaxonomyView taxonomy) { }

    public record SnapshotBinding(String targetType, UUID targetId, UUID materialId, String materialName,
            String versionLabel, boolean openable) { }

    public record CourseChapter(UUID chapterId, String title, int seq, List<CourseSectionRef> sections) { }

    public record CourseSectionRef(UUID sectionId, String title, int seq) { }

    public enum MaterialScope { PUBLIC, ALL }

    public record CourseMaterial(UUID materialId, String materialName, String targetType, UUID targetId,
            UUID materialVersionId, String mediaType) { }

    public record AccessSummary(long studentCount) { }

    public record CourseDetail(UUID courseId, UUID contentId, String name, String intro, List<CourseChapter> chapters,
            List<CourseMaterial> materials, AccessSummary accessSummary, int materialTotal,
            List<String> materialTypes, boolean hasPractice) { }

    public record CourseOutline(UUID courseId, UUID contentId, List<CourseChapter> chapters) { }

    public record SectionBody(UUID courseId, UUID contentId, UUID sectionId, String title, String chapterTitle,
            String bodyMarkdown, List<SectionReferenceView> references, long prefetchBytes, Neighbor prev,
            Neighbor next, boolean hasPractice) { }

    public record Neighbor(UUID sectionId, String title) { }

    public record PrefetchTooLarge(String prefetchOutcome, long requiredBytes, UUID contentId) { }

    public record MaintainersView(List<AccountSummary> maintainers) { }

    public record MaintenanceItem(UUID itemId, UUID courseId, String courseName, UUID sourceReviewRequestId,
            String requirement, String disposition, String status, AccountSummary assignee, long revision,
            String progress, String conclusion, MaintenanceTransfer pendingTransfer,
            List<MaintenanceCandidate> transferCandidates, List<String> allowedActions,
            Instant createdAt, Instant updatedAt, Instant closedAt) { }

    public record MaintenanceCandidate(UUID accountId, String displayName, String email) { }

    public record MaintenanceTransfer(UUID transferId, UUID targetAccountId, String targetDisplayName,
            Instant requestedAt) { }

    public record MaintenancePage(List<MaintenanceItem> items, int page, int size, long total) { }

    public record MaintenanceEvent(int seq, Instant occurredAt, String actorType, AccountSummary actor, String action,
            AccountSummary fromAssignee, AccountSummary toAssignee, UUID transferId, AccountSummary targetUser,
            String reason, String progress, String conclusion) { }

    public record MaintenanceHistoryPage(List<MaintenanceEvent> items, int page, int size, long total) { }

    public record PublicationRetryAccepted(UUID candidateId, long publicationEpoch, long attempt) { }

}
