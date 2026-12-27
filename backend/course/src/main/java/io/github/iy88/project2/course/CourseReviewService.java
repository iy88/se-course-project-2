package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-09 to C-14 review decisions, frozen candidates, retry and snapshots. */
@Service
public class CourseReviewService extends CourseSupport {
    private final PublicationPort publications;
    private final CourseIndexOutbox indexOutbox;
    private final CourseMaintenanceWorkflow maintenanceWorkflow;
    private final CourseJointReviewSupport joint;

    public CourseReviewService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            PublicationPort publications, CourseIndexOutbox indexOutbox,
            CourseMaintenanceWorkflow maintenanceWorkflow) {
        super(repo, accountNames, materials);
        this.publications = publications;
        this.indexOutbox = indexOutbox;
        this.maintenanceWorkflow = maintenanceWorkflow;
        this.joint = new CourseJointReviewSupport(repo, accountNames, materials);
    }

    public record Submission(String type, long draftRevision, String note) { }

    public record OfflineSubmission(String reason) { }

    public record Decision(String decision, Long targetRevision, String reason, Boolean requireModification,
            String modificationRequirement) { }

    @Transactional
    public CourseViews.ReviewRequestView submit(Actor actor, UUID courseId, Submission input) {
        CourseEntity course = repo.course(courseId, true).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        requireEditor(course, actor);
        if (input.draftRevision() != course.draftRevision) {
            throw CourseFailure.conflict("DRAFT_REVISION_CONFLICT", "The draft changed; reload before submitting.",
                    Map.of("draftRevision", course.draftRevision));
        }
        String type = input.type();
        boolean practiceOnly = "PRACTICE_UPDATE".equals(type);
        validateReviewType(course, type);
        repo.openRequest(courseId).ifPresent(existing -> {
            throw CourseFailure.conflict("REVIEW_REQUEST_EXISTS", "An open review request already exists.",
                    Map.of("requestId", existing.id));
        });
        Instant now = Instant.now();
        UUID requestId = UUID.randomUUID();
        CourseContentEntity draftContent = draft(courseId);
        CourseContentEntity source = practiceOnly ? practiceBase(course, draftContent) : draftContent;
        List<CourseReviewMaterialEntity> attachments = practiceOnly ? List.of()
                : joint.freezeMaterials(actor, requestId, draftContent, now);
        CourseContentEntity candidate = freezeCandidate(courseId, source, course.draftRevision, now);
        for (var paper : repo.practices(draftContent.id)) {
            repo.persist(paper.copy(candidate.id));
        }
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = type;
        request.status = OPEN;
        request.targetRevision = course.draftRevision;
        request.applicantId = actor.accountId();
        request.applicantRole = actor.role();
        request.reason = input.note();
        request.submittedAt = now;
        request.candidateContentId = candidate.id;
        request.previousSnapshotId = previousSnapshotId(courseId, type);
        repo.persist(request);
        for (CourseReviewMaterialEntity attachment : attachments) {
            repo.persist(attachment);
        }
        try {
            repo.flush();
        } catch (jakarta.persistence.PersistenceException failure) {
            throw CourseFailure.conflict("REVIEW_REQUEST_EXISTS", "An open review request already exists.");
        }
        maintenanceWorkflow.notifyReviewSubmitted(request.id, request.submittedAt);
        return view(request, List.of());
    }

    @Transactional
    public CourseViews.ReviewRequestView submitOffline(Actor actor, UUID courseId, OfflineSubmission input) {
        requireEditor(courseId, actor);
        CourseEntity course = requireCourse(courseId);
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.conflict("COURSE_NOT_PUBLISHED", "The course is not published.");
        }
        if (input.reason() == null || input.reason().isBlank()) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "A reason is required.");
        }
        repo.openRequest(courseId).ifPresent(existing -> {
            throw CourseFailure.conflict("REVIEW_REQUEST_EXISTS", "An open review request already exists.",
                    Map.of("requestId", existing.id));
        });
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = UUID.randomUUID();
        request.courseId = courseId;
        request.type = "OFFLINE";
        request.status = OPEN;
        request.targetRevision = course.draftRevision;
        request.applicantId = actor.accountId();
        request.applicantRole = actor.role();
        request.reason = input.reason().trim();
        request.submittedAt = Instant.now();
        request.previousSnapshotId = repo.latestPublishedSnapshot(courseId)
                .map(snapshot -> snapshot.id).orElse(null);
        repo.persist(request);
        repo.flush();
        maintenanceWorkflow.notifyReviewSubmitted(request.id, request.submittedAt);
        return view(request, List.of());
    }

    @Transactional
    public CourseViews.ReviewRequestView decide(Actor actor, UUID requestId, Decision input) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        CourseReviewRequestEntity request = repo.request(requestId, true).orElseThrow(() ->
                CourseFailure.notFound("REVIEW_REQUEST_NOT_FOUND", "Review request not found."));
        if ("REJECT".equals(input.decision())) {
            return reject(actor, request, input);
        }
        if (!"APPROVE".equals(input.decision())) {
            throw CourseFailure.badRequest("INVALID_DECISION", "Unsupported decision.");
        }
        if ("APPROVED".equals(request.status)) {
            return view(request, List.of());
        }
        if (!OPEN.equals(request.status)) {
            throw CourseFailure.conflict("REVIEW_REQUEST_CLOSED", "The review request is already closed.");
        }
        if (!"OFFLINE".equals(request.type) && input.targetRevision() != null
                && input.targetRevision() != request.targetRevision) {
            throw CourseFailure.conflict("DRAFT_REVISION_STALE", "The review target changed after submission.",
                    Map.of("draftRevision", request.targetRevision));
        }
        List<CourseReviewMaterialEntity> attachments = attachments(request.id);
        if (!"OFFLINE".equals(request.type) && !attachments.isEmpty()) {
            materials.approveJointMaterials(request.id, CourseJointReviewSupport.refs(attachments),
                    actor.accountId(), actor.role(), Instant.now());
        }
        CourseEntity course = repo.course(request.courseId, true).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        if ("OFFLINE".equals(request.type)) {
            approveOffline(actor, request, course);
        } else {
            approvePublish(actor, request, course);
        }
        repo.flush();
        return view(request, List.of());
    }

    @Transactional
    public CourseViews.ReviewRequestView withdraw(Actor actor, UUID requestId) {
        CourseReviewRequestEntity request = repo.request(requestId, true).orElseThrow(() ->
                CourseFailure.notFound("REVIEW_REQUEST_NOT_FOUND", "Review request not found."));
        if (!request.applicantId.equals(actor.accountId())) {
            throw CourseFailure.forbidden();
        }
        if (!OPEN.equals(request.status)) {
            throw CourseFailure.conflict("REVIEW_REQUEST_CLOSED", "The review request is already closed.");
        }
        Instant now = Instant.now();
        List<CourseReviewMaterialEntity> attachments = attachments(request.id);
        if (!attachments.isEmpty()) {
            materials.withdrawJointMaterials(request.id, CourseJointReviewSupport.refs(attachments),
                    "课程联合审核申请已撤回。", now);
        }
        request.status = "WITHDRAWN";
        request.decidedAt = now;
        repo.flush();
        return view(request, List.of());
    }

    @Transactional(readOnly = true)
    public CourseViews.ReviewQueuePage queue(String type, String status, int page, int size) {
        List<CourseReviewRequestEntity> rows = repo.reviewQueue(type, status, Math.toIntExact(pageOffset(page, size)),
                size);
        long total = repo.reviewQueueCount(type, status);
        java.util.Set<UUID> courseIds = new java.util.HashSet<>();
        for (CourseReviewRequestEntity row : rows) {
            courseIds.add(row.courseId);
        }
        java.util.Map<UUID, String> names = repo.courseNames(courseIds);
        List<CourseViews.ReviewRequestView> items = new ArrayList<>();
        for (CourseReviewRequestEntity row : rows) {
            items.add(view(row, List.of(), names.getOrDefault(row.courseId, "")));
        }
        return new CourseViews.ReviewQueuePage(items, page, size, total);
    }

    @Transactional(readOnly = true)
    public CourseViews.FrozenReviewDetails detail(UUID requestId) {
        CourseReviewRequestEntity request = repo.request(requestId, false).orElseThrow(() ->
                CourseFailure.notFound("REVIEW_REQUEST_NOT_FOUND", "Review request not found."));
        CourseViews.FrozenCandidate candidate = null;
        CourseViews.TaxonomyView taxonomy = null;
        List<CourseReviewMaterialEntity> attachments = attachments(requestId);
        List<CourseViews.Precheck> prechecks = publicationPrechecks(request);
        prechecks.addAll(joint.jointPrechecks(request, attachments));
        if (!"OFFLINE".equals(request.type)) {
            CourseContentEntity content = requireFrozenCandidate(request);
            candidate = new CourseViews.FrozenCandidate(frozenContent(content), snapshotBindingViews(content.id, null));
            taxonomy = taxonomy(content.id);
            prechecks.add(new CourseViews.Precheck("BINDING_MATERIAL_CHECK_DEFERRED",
                    "Material eligibility is rechecked during publication."));
        }
        CourseViews.SnapshotDetails previous = request.previousSnapshotId == null ? null
                : repo.snapshot(request.previousSnapshotId)
                        .map(snapshot -> snapshotDetails(snapshot.id, request.courseId)).orElse(null);
        return new CourseViews.FrozenReviewDetails(view(request, prechecks), candidate, previous, taxonomy,
                joint.attachedMaterials(requestId, attachments));
    }

    @Transactional(readOnly = true)
    public CourseViews.SnapshotPage snapshots(Actor actor, UUID courseId, int page, int size) {
        requireMaintainerOrAdmin(courseId, actor);
        List<CourseViews.SnapshotSummary> items = repo.snapshots(courseId, Math.toIntExact(pageOffset(page, size)),
                size).stream()
                .map(value -> new CourseViews.SnapshotSummary(value.id, value.event, value.publishedFlag,
                        value.takenAt))
                .toList();
        return new CourseViews.SnapshotPage(items, page, size, repo.snapshotCount(courseId));
    }

    private UUID previousSnapshotId(UUID courseId, String type) {
        return "FIRST_PUBLISH".equals(type) ? null
                : repo.latestPublishedSnapshot(courseId).map(snapshot -> snapshot.id).orElse(null);
    }

    @Transactional(readOnly = true)
    public CourseViews.SnapshotDetails snapshotDetails(Actor actor, UUID courseId, UUID snapshotId) {
        requireMaintainerOrAdmin(courseId, actor);
        return snapshotDetails(snapshotId, courseId);
    }

    @Transactional
    public CourseViews.PublicationRetryAccepted retry(Actor actor, UUID contentId, String idempotencyKey) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        CoursePublicationEntity publication = repo.publication(contentId).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        CourseEntity course = repo.course(publication.courseId, true).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        repo.refreshPublication(publication);
        if ("SUPERSEDED".equals(publication.status)) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The candidate is superseded.");
        }
        if ("INVALIDATED".equals(publication.status)) {
            throw CourseFailure.conflict("CANDIDATE_INVALIDATED",
                    "The candidate failed a business check and requires resubmission.");
        }
        if (course.publicationEpoch != publication.publicationEpoch) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED", "The candidate is no longer current.");
        }
        if (!"FAILED".equals(publication.status)) {
            throw CourseFailure.conflict("CANDIDATE_NOT_RETRYABLE", "The candidate is not a failed publication.");
        }
        String digest = publication.inputDigest;
        PublicationPort.Candidate candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                publication.courseId, contentId, publication.publicationEpoch, digest);
        PublicationPort.ExecutionKey execution = publications.requestRetry(candidate,
                idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey);
        publication.attempt = execution.attempt();
        publication.status = "PENDING";
        publication.failureCode = null;
        publication.updatedAt = Instant.now();
        repo.flush();
        return new CourseViews.PublicationRetryAccepted(contentId, publication.publicationEpoch,
                execution.attempt());
    }

    private void approveOffline(Actor actor, CourseReviewRequestEntity request, CourseEntity course) {
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.conflict("COURSE_NOT_PUBLISHED", "The course is already offline.");
        }
        Instant now = Instant.now();
        UUID publishedContentId = course.currentPublishedContentId;
        CourseSnapshotEntity snapshot = new CourseSnapshotEntity();
        snapshot.id = UUID.randomUUID();
        snapshot.courseId = course.id;
        snapshot.event = "OFFLINE";
        snapshot.contentId = publishedContentId;
        snapshot.publishedFlag = false;
        snapshot.reviewRequestId = request.id;
        snapshot.takenAt = now;
        snapshot.takenBy = actor.accountId();
        repo.persist(snapshot);
        addSnapshotBindings(snapshot.id, publishedContentId);
        supersedePublications(course.id, null, now)
                .forEach(value -> indexOutbox.recordPublishedCleanup(value, now));
        repo.publication(publishedContentId).ifPresent(value -> indexOutbox.recordPublishedCleanup(value, now));
        course.currentPublishedContentId = null;
        course.publicationEpoch++;
        course.publicationStatus = "OFFLINE";
        course.updatedAt = now;
        indexOutbox.recordVisibilityChange(course.id, snapshot.id, now);
        request.status = "APPROVED";
        request.reviewerId = actor.accountId();
        request.reviewerRole = actor.role();
        request.decidedAt = now;
        request.snapshotId = snapshot.id;
        publications.visibilityChanged();
    }

    private static void validateReviewType(CourseEntity course, String type) {
        if (!"PRACTICE_UPDATE".equals(type) && !"FIRST_PUBLISH".equals(type) && !"UPDATE_PUBLISH".equals(type)
                && !"REPUBLISH".equals(type)) {
            throw CourseFailure.badRequest("INVALID_REVIEW_TYPE", "Unsupported review type.");
        }
        if ("FIRST_PUBLISH".equals(type)
                && (course.currentPublishedContentId != null || course.firstPublishedAt != null)) {
            throw CourseFailure.conflict("REVIEW_TYPE_INVALID", "The course was already published.");
        }
        if (("PRACTICE_UPDATE".equals(type) || "UPDATE_PUBLISH".equals(type)) && course.currentPublishedContentId == null) {
            throw CourseFailure.conflict("REVIEW_TYPE_INVALID", "The course is not currently published.");
        }
        if ("REPUBLISH".equals(type)
                && (course.firstPublishedAt == null || course.currentPublishedContentId != null)) {
            throw CourseFailure.conflict("REVIEW_TYPE_INVALID", "The course cannot be republished in this state.");
        }
    }

    private CourseContentEntity practiceBase(CourseEntity course, CourseContentEntity draft) {
        var base = published(course);
        var papers = practiceDrafts(draft.id);
        var prior = practiceDrafts(base.id);
        if (prior.equals(papers)) {
            throw CourseFailure.conflict("PRACTICE_UNCHANGED", "练习尚未变更。");
        }
        if (papers.stream().anyMatch(p -> p.sectionId() != null && repo.section(base.id, p.sectionId()).isEmpty())
                || prior.stream().anyMatch(p -> p.sectionId() != null && repo.section(draft.id, p.sectionId()).isEmpty())) {
            throw CourseFailure.conflict("PRACTICE_SECTION_CHANGED", "请将小节结构变更和练习一同送审。");
        }
        return base;
    }

    private void approvePublish(Actor actor, CourseReviewRequestEntity request, CourseEntity course) {
        if ("PRACTICE_UPDATE".equals(request.type)
                && (course.currentPublishedContentId == null || request.previousSnapshotId == null
                || !repo.snapshot(request.previousSnapshotId).map(s -> s.contentId)
                        .filter(course.currentPublishedContentId::equals).isPresent())) {
            throw CourseFailure.conflict("PRACTICE_BASE_CHANGED", "上线内容已变更，请重新送审。");
        }
        if (request.targetRevision != course.draftRevision) {
            throw CourseFailure.conflict("DRAFT_REVISION_STALE", "The draft changed after submission.",
                    Map.of("draftRevision", course.draftRevision));
        }
        Instant now = Instant.now();
        CourseContentEntity candidate = requireFrozenCandidate(request);
        if (candidate.revision != request.targetRevision) {
            throw CourseFailure.conflict("CANDIDATE_SUPERSEDED",
                    "The frozen review candidate is no longer current.");
        }
        UUID candidateId = candidate.id;

        request.status = "APPROVED";
        request.reviewerId = actor.accountId();
        request.reviewerRole = actor.role();
        request.decidedAt = now;
        request.publicationContentId = candidateId;

        course.publicationStatus = "PENDING_PUBLICATION";
        course.lastPublicationError = null;
        course.updatedAt = now;

        CoursePublicationEntity publication = new CoursePublicationEntity();
        publication.contentId = candidateId;
        publication.courseId = course.id;
        publication.expectedPublishedContentId = course.currentPublishedContentId;
        publication.publicationEpoch = course.publicationEpoch;
        publication.status = "PENDING";
        publication.attempt = 1;
        String inputDigest = freezeDigest(candidate);
        publication.inputDigest = inputDigest;
        publication.createdAt = now;
        publication.updatedAt = now;
        repo.persist(publication);
        supersedePublications(course.id, candidateId, now)
                .forEach(value -> indexOutbox.recordPublishedCleanup(value, now));

        indexOutbox.recordIntent(new PublicationPort.Intent(new PublicationPort.Candidate(
                PublicationPort.Kind.COURSE, course.id, candidateId, course.publicationEpoch, inputDigest),
                course.currentPublishedContentId, null, null), now);
    }

    private CourseContentEntity freezeCandidate(UUID courseId, CourseContentEntity draft, long targetRevision,
            Instant now) {
        UUID candidateId = UUID.randomUUID();
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = candidateId;
        candidate.courseId = courseId;
        candidate.kind = PUBLISHED;
        candidate.revision = targetRevision;
        candidate.name = draft.name;
        candidate.intro = draft.intro;
        candidate.coverObjectKey = draft.coverObjectKey;
        candidate.coverMediaType = draft.coverMediaType;
        candidate.categoryId = draft.categoryId;
        candidate.createdAt = now;
        repo.persist(candidate);
        copyChapters(draft.id, candidateId);
        repo.flush();
        copySections(draft.id, candidateId);
        repo.flush();
        copyBindings(draft.id, candidateId);
        copyReferences(draft.id, candidateId);
        copyContentTags(draft.id, candidateId);
        if (DRAFT.equals(draft.kind)) {
            copyCategoryRenames(draft.id, candidateId);
            copyTagRenames(draft.id, candidateId);
        }
        return candidate;
    }

    private void copyChapters(UUID sourceContentId, UUID targetContentId) {
        for (CourseChapterEntity chapter : repo.chapters(sourceContentId)) {
            CourseChapterEntity copy = new CourseChapterEntity();
            copy.id = UUID.randomUUID();
            copy.chapterId = chapter.chapterId;
            copy.contentId = targetContentId;
            copy.seq = chapter.seq;
            copy.title = chapter.title;
            repo.persist(copy);
        }
    }

    private void copySections(UUID sourceContentId, UUID targetContentId) {
        for (CourseSectionEntity section : repo.sections(sourceContentId)) {
            CourseSectionEntity copy = new CourseSectionEntity();
            copy.id = UUID.randomUUID();
            copy.sectionId = section.sectionId;
            copy.contentId = targetContentId;
            copy.chapterId = section.chapterId;
            copy.seq = section.seq;
            copy.title = section.title;
            copy.bodyMarkdown = section.bodyMarkdown;
            repo.persist(copy);
        }
    }

    private void copyBindings(UUID sourceContentId, UUID targetContentId) {
        for (CourseBindingEntity binding : repo.bindings(sourceContentId)) {
            CourseBindingEntity copy = new CourseBindingEntity();
            copy.id = UUID.randomUUID();
            copy.contentId = targetContentId;
            copy.targetType = binding.targetType;
            copy.targetId = binding.targetId;
            copy.materialId = binding.materialId;
            copy.createdBy = binding.createdBy;
            copy.createdAt = binding.createdAt;
            repo.persist(copy);
        }
    }

    private void copyReferences(UUID sourceContentId, UUID targetContentId) {
        for (CourseSectionReferenceEntity reference : repo.references(sourceContentId)) {
            CourseSectionReferenceEntity copy = new CourseSectionReferenceEntity();
            copy.id = UUID.randomUUID();
            copy.contentId = targetContentId;
            copy.sectionId = reference.sectionId;
            copy.referenceId = reference.referenceId;
            copy.logicalFileId = reference.logicalFileId;
            copy.materialId = reference.materialId;
            copy.displayMode = reference.displayMode;
            copy.ordinal = reference.ordinal;
            repo.persist(copy);
        }
    }

    private void copyContentTags(UUID sourceContentId, UUID targetContentId) {
        for (CourseContentTagEntity tag : repo.contentTags(sourceContentId)) {
            CourseContentTagEntity copy = new CourseContentTagEntity();
            copy.id = UUID.randomUUID();
            copy.contentId = targetContentId;
            copy.tagId = tag.tagId;
            repo.persist(copy);
        }
    }

    private void copyCategoryRenames(UUID sourceContentId, UUID targetContentId) {
        for (CourseCategoryRenameProposalEntity rename : repo.categoryRenames(sourceContentId)) {
            CourseCategoryRenameProposalEntity copy = new CourseCategoryRenameProposalEntity();
            copy.id = UUID.randomUUID();
            copy.contentId = targetContentId;
            copy.directoryId = rename.directoryId;
            copy.expectedDirectoryRevision = rename.expectedDirectoryRevision;
            copy.originalName = rename.originalName;
            copy.proposedName = rename.proposedName;
            copy.proposedNormalizedName = rename.proposedNormalizedName;
            repo.persist(copy);
        }
    }

    private void copyTagRenames(UUID sourceContentId, UUID targetContentId) {
        for (CourseTagRenameProposalEntity rename : repo.tagRenames(sourceContentId)) {
            CourseTagRenameProposalEntity copy = new CourseTagRenameProposalEntity();
            copy.id = UUID.randomUUID();
            copy.contentId = targetContentId;
            copy.directoryId = rename.directoryId;
            copy.expectedDirectoryRevision = rename.expectedDirectoryRevision;
            copy.originalName = rename.originalName;
            copy.proposedName = rename.proposedName;
            copy.proposedNormalizedName = rename.proposedNormalizedName;
            repo.persist(copy);
        }
    }

    private CourseViews.ReviewRequestView reject(Actor actor, CourseReviewRequestEntity request, Decision input) {
        if ("REJECTED".equals(request.status)) {
            return view(request, List.of());
        }
        if (!OPEN.equals(request.status)) {
            throw CourseFailure.conflict("REVIEW_REQUEST_CLOSED", "The review request is already closed.");
        }
        if (input.reason() == null || input.reason().isBlank()) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "A rejection reason is required.");
        }
        boolean requireModification = Boolean.TRUE.equals(input.requireModification());
        if (requireModification
                && (input.modificationRequirement() == null || input.modificationRequirement().isBlank())) {
            throw CourseFailure.badRequest("MODIFICATION_REQUIREMENT_REQUIRED",
                    "The modification requirement is required.");
        }
        Instant now = Instant.now();
        List<CourseReviewMaterialEntity> attachments = attachments(request.id);
        if (!attachments.isEmpty()) {
            materials.rejectJointMaterials(request.id, CourseJointReviewSupport.refs(attachments),
                    actor.accountId(), actor.role(), input.reason().trim(), now);
        }
        request.status = "REJECTED";
        request.reason = input.reason().trim();
        request.reviewerId = actor.accountId();
        request.reviewerRole = actor.role();
        request.decidedAt = now;
        request.requireModification = requireModification;
        request.modificationRequirement = requireModification ? input.modificationRequirement().trim() : null;
        List<CourseViews.Precheck> prechecks = new ArrayList<>();
        if (requireModification) {
            String requirement = input.modificationRequirement().trim();
            Set<UUID> qualifiedMaintainers = maintenanceWorkflow.qualifiedMaintainerIds(request.courseId);
            boolean hasMaintainers = !qualifiedMaintainers.isEmpty();
            CourseMaintenanceItemEntity item = new CourseMaintenanceItemEntity();
            item.id = UUID.randomUUID();
            item.courseId = request.courseId;
            item.sourceReviewRequestId = request.id;
            item.requirement = requirement;
            item.disposition = hasMaintainers ? "SHARED_POOL" : "ADMIN_PENDING";
            item.status = OPEN;
            item.revision = 1;
            item.updatedAt = now;
            item.createdBy = actor.accountId();
            item.createdAt = now;
            repo.persist(item);
            CourseMaintenanceEventEntity event = maintenanceEvent(item.id, 1, "CREATED", actor, null, null,
                    null, null, requirement, null);
            maintenanceWorkflow.notifyCreated(item, event, item.disposition);
            prechecks.add(new CourseViews.Precheck("MAINTENANCE_ITEM_CREATED",
                    "A maintenance item was created for the requested changes."));
        }
        repo.flush();
        return view(request, prechecks);
    }

    private void addSnapshotBindings(UUID snapshotId, UUID contentId) {
        for (CourseBindingEntity binding : repo.bindings(contentId)) {
            CourseSnapshotBindingEntity row = new CourseSnapshotBindingEntity();
            row.id = UUID.randomUUID();
            row.snapshotId = snapshotId;
            row.targetType = binding.targetType;
            row.targetId = binding.targetId;
            row.materialId = binding.materialId;
            row.materialNameSnapshot = materialNames(List.of(binding.materialId))
                    .getOrDefault(binding.materialId, binding.materialId.toString());
            row.materialVersionLabelSnapshot = null;
            repo.persist(row);
        }
    }

    private CourseMaintenanceEventEntity maintenanceEvent(UUID itemId, int seq, String action, Actor actor,
            UUID fromAssignee,
            UUID toAssignee, UUID transferId, UUID targetAccount, String reason, String progress) {
        CourseMaintenanceEventEntity event = new CourseMaintenanceEventEntity();
        event.id = UUID.randomUUID();
        event.itemId = itemId;
        event.seq = seq;
        event.occurredAt = Instant.now();
        event.actorType = "ACCOUNT";
        event.actorId = actor.accountId();
        event.action = action;
        event.fromAssigneeId = fromAssignee;
        event.toAssigneeId = toAssignee;
        event.transferId = transferId;
        event.targetAccountId = targetAccount;
        event.reason = reason;
        event.progress = progress;
        repo.persist(event);
        return event;
    }

    private CourseContentEntity requireFrozenCandidate(CourseReviewRequestEntity request) {
        if (request.candidateContentId == null) {
            throw CourseFailure.conflict("REVIEW_CANDIDATE_MISSING", "The submitted review candidate is missing.");
        }
        CourseContentEntity content = repo.content(request.candidateContentId).orElseThrow(() ->
                CourseFailure.conflict("REVIEW_CANDIDATE_MISSING", "The submitted review candidate is missing."));
        if (!content.courseId.equals(request.courseId)) {
            throw CourseFailure.conflict("REVIEW_CANDIDATE_MISSING", "The submitted review candidate is missing.");
        }
        return content;
    }

    private CourseViews.ReviewRequestView view(CourseReviewRequestEntity request, List<CourseViews.Precheck> prechecks) {
        String courseName = repo.course(request.courseId, false).map(course -> course.name).orElse("");
        return view(request, prechecks, courseName);
    }

    private CourseViews.ReviewRequestView view(CourseReviewRequestEntity request, List<CourseViews.Precheck> prechecks,
            String courseName) {
        UUID maintenanceItemId = repo.maintenanceItemByRequest(request.id).map(item -> item.id).orElse(null);
        List<CourseReviewMaterialEntity> attachments = attachments(request.id);
        return new CourseViews.ReviewRequestView(request.id, request.courseId, courseName, request.type, request.status,
                request.targetRevision, account(request.applicantId), account(request.reviewerId), request.reason,
                request.requireModification, request.modificationRequirement, maintenanceItemId, request.submittedAt,
                request.decidedAt, request.publicationContentId, request.snapshotId, prechecks, !attachments.isEmpty(),
                joint.publicationProgress(request, attachments));
    }

    private List<CourseReviewMaterialEntity> attachments(UUID requestId) {
        List<CourseReviewMaterialEntity> rows = repo.reviewMaterials(requestId);
        return rows == null ? List.of() : rows;
    }

    private CourseViews.SnapshotDetails snapshotDetails(UUID snapshotId, UUID courseId) {
        CourseSnapshotEntity snapshot = repo.snapshot(snapshotId)
                .filter(value -> value.courseId.equals(courseId))
                .orElseThrow(() -> CourseFailure.notFound("SNAPSHOT_NOT_FOUND", "Snapshot not found."));
        CourseContentEntity content = repo.content(snapshot.contentId).orElseThrow(() ->
                CourseFailure.notFound("COURSE_CONTENT_NOT_FOUND", "Snapshot content not found."));
        return new CourseViews.SnapshotDetails(snapshot.id, snapshot.event, snapshot.publishedFlag,
                snapshot.takenAt, frozenContent(content), snapshotBindingViews(content.id, snapshot.id),
                taxonomy(content.id));
    }

    private List<CourseViews.Precheck> publicationPrechecks(CourseReviewRequestEntity request) {
        List<CourseViews.Precheck> prechecks = new ArrayList<>();
        if (request.publicationContentId == null) {
            return prechecks;
        }
        repo.publication(request.publicationContentId).ifPresent(publication -> {
            if ("FAILED".equals(publication.status)) {
                prechecks.add(new CourseViews.Precheck("PUBLICATION_FAILED",
                        "索引核验失败，管理员可重试同一候选。", publication.failureCode));
            } else if ("INVALIDATED".equals(publication.status)) {
                prechecks.add(new CourseViews.Precheck("PUBLICATION_INVALIDATED",
                        "发布候选已失效，需要修改草稿后重新送审。", publication.failureCode));
            } else if ("PENDING".equals(publication.status)) {
                prechecks.add(new CourseViews.Precheck("PUBLICATION_PENDING", "候选已批准，正在等待发布核验。"));
            } else if ("SUPERSEDED".equals(publication.status)) {
                prechecks.add(new CourseViews.Precheck("PUBLICATION_SUPERSEDED", "候选已作废，需要重新送审。"));
            }
        });
        return prechecks;
    }

    private CourseViews.FrozenContent frozenContent(CourseContentEntity content) {
        List<CourseViews.SnapshotChapter> chapters = repo.chapters(content.id).stream()
                .map(value -> new CourseViews.SnapshotChapter(value.chapterId, value.seq, value.title)).toList();
        Map<UUID, String> referenceNames = materialNames(repo.references(content.id).stream()
                .map(value -> value.materialId).filter(Objects::nonNull).distinct().toList());
        List<CourseViews.SnapshotSection> sections = new ArrayList<>();
        for (CourseSectionEntity section : repo.sections(content.id)) {
            sections.add(new CourseViews.SnapshotSection(section.sectionId, section.chapterId, section.title,
                    section.seq, section.bodyMarkdown, repo.references(content.id, section.sectionId).stream()
                            .map(value -> new CourseViews.SectionReferenceView(value.referenceId, value.logicalFileId,
                                    value.displayMode, referenceNames.getOrDefault(value.materialId, "")))
                            .toList()));
        }
        return new CourseViews.FrozenContent(content.name, content.intro,
                CourseCoverUrls.authorizedUrl(content.courseId, content.id, content.coverObjectKey), chapters,
                sections, practiceDrafts(content.id));
    }

    private List<CourseViews.SnapshotBinding> snapshotBindingViews(UUID contentId, UUID snapshotId) {
        if (snapshotId == null) {
            return repo.bindings(contentId).stream()
                    .map(value -> new CourseViews.SnapshotBinding(value.targetType, value.targetId, value.materialId,
                            materialNames(List.of(value.materialId)).getOrDefault(value.materialId,
                                    value.materialId.toString()), null, false))
                    .toList();
        }
        return repo.snapshotBindings(snapshotId).stream()
                .map(value -> new CourseViews.SnapshotBinding(value.targetType, value.targetId, value.materialId,
                        value.materialNameSnapshot, value.materialVersionLabelSnapshot, false))
                .toList();
    }

    private CourseViews.TaxonomyView taxonomy(UUID contentId) {
        CourseContentEntity content = repo.content(contentId).orElseThrow();
        CourseViews.TaxonomyEntry category = content.categoryId == null ? null
                : repo.category(content.categoryId, false)
                        .map(value -> new CourseViews.TaxonomyEntry(value.id, value.name, value.status,
                                value.directoryRevision, value.sortOrder)).orElse(null);
        List<CourseViews.TaxonomyEntry> tags = new ArrayList<>();
        for (CourseContentTagEntity tag : repo.contentTags(contentId)) {
            repo.tag(tag.tagId, false).ifPresent(value -> tags.add(new CourseViews.TaxonomyEntry(value.id,
                    value.name, value.status, value.directoryRevision, value.sortOrder)));
        }
        CourseViews.RenameInput renameCategory = repo.categoryRenames(contentId).stream()
                .map(value -> new CourseViews.RenameInput(value.directoryId, value.expectedDirectoryRevision,
                        value.proposedName))
                .findFirst().orElse(null);
        List<CourseViews.RenameInput> renameTags = repo.tagRenames(contentId).stream()
                .map(value -> new CourseViews.RenameInput(value.directoryId, value.expectedDirectoryRevision,
                        value.proposedName))
                .toList();
        return new CourseViews.TaxonomyView(content.revision, category, tags, renameCategory, renameTags);
    }

}
