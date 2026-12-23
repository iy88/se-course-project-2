package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.feedback.FeedbackCommands;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.feedback.FeedbackQueries;
import io.github.iy88.project2.feedback.FeedbackStage;
import io.github.iy88.project2.feedback.FeedbackSubmissions;
import io.github.iy88.project2.feedback.FeedbackViews;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PageRequest;
import io.github.iy88.project2.http.PaginationLimits;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** HTTP adapters for FB-01 to FB-07 and FB-09. */
@RestController
@ApiAccess(ApiAccess.Mode.SESSION)
@RequestMapping("/api/v1")
public class FeedbackController {
    private static final String FEEDBACKS = "/feedbacks";
    private static final String FEEDBACK = FEEDBACKS + "/{feedbackId}";
    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final Set<FeedbackStage> SUBMITTER_STAGES = Set.of(FeedbackStage.PENDING,
            FeedbackStage.IN_PROGRESS, FeedbackStage.REPLIED);
    private static final Set<FeedbackStage> INBOX_STAGES = Set.of(FeedbackStage.PENDING,
            FeedbackStage.IN_PROGRESS);

    private final FeedbackSubmissions submissions;
    private final FeedbackHandling handling;
    private final FeedbackQueries queries;
    private final PaginationLimits paginationLimits;

    public FeedbackController(FeedbackSubmissions submissions, FeedbackHandling handling, FeedbackQueries queries,
            PaginationLimits paginationLimits) {
        this.submissions = submissions;
        this.handling = handling;
        this.queries = queries;
        this.paginationLimits = paginationLimits;
    }

    @GetMapping(FEEDBACKS)
    FeedbackViews.FeedbackUserPage mine(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) String stage, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        PageRequest paging = paging(page, size);
        return queries.mine(identity.accountId(), stage(stage, 422, SUBMITTER_STAGES), paging.page(), paging.size());
    }

    @PostMapping(FEEDBACKS)
    @ResponseStatus(HttpStatus.CREATED)
    FeedbackViews.FeedbackSubmitResult submit(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestBody SubmitFeedbackRequest body) {
        return submissions.submit(identity.accountId(), identity.accessLevel(), idempotencyKey,
                new FeedbackCommands.SubmitFeedback(body.targetType(), body.targetId(), body.type(), body.description(),
                        body.contentId(), body.courseId(), materials(body.relatedMaterials()), body.materialOpenVisitId()));
    }

    @GetMapping(FEEDBACK)
    FeedbackViews.FeedbackDetail detail(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId) {
        return queries.detail(identity.accountId(), identity.accessLevel(), feedbackId);
    }

    @GetMapping(FEEDBACK + "/assignment-candidates")
    List<FeedbackViews.AssignmentCandidate> assignmentCandidates(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId) {
        return handling.assignmentCandidates(identity.accountId(), identity.accessLevel(), feedbackId);
    }

    @PostMapping(FEEDBACK + "/assignment")
    FeedbackViews.FeedbackAssignmentResult assign(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId,
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @RequestBody AssignmentRequest body) {
        // Only submission receipts are persisted. A repeated assignment is rejected by the
        // expected revision check, so the optional key is validated but never replayed.
        validateIdempotencyKey(idempotencyKey);
        return handling.assign(identity.accountId(), identity.accessLevel(), feedbackId,
                new FeedbackCommands.Assignment(body.action(), body.reason(), body.expectedRevision(),
                        body.assigneeId()));
    }

    @PostMapping(FEEDBACK + "/conclusions")
    FeedbackViews.FeedbackConcluded conclude(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId, @RequestBody ConclusionRequest body) {
        return handling.conclude(identity.accountId(), identity.accessLevel(), feedbackId,
                new FeedbackCommands.Conclusion(body.result(), body.basis(), body.needRevision(),
                        body.expectedRevision()));
    }

    @PostMapping(FEEDBACK + "/disputes")
    FeedbackViews.FeedbackDisputed dispute(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId, @RequestBody DisputeRequest body) {
        return handling.dispute(identity.accountId(), identity.accessLevel(), feedbackId,
                new FeedbackCommands.Dispute(body.reason()));
    }

    @PostMapping(FEEDBACK + "/acceptance")
    FeedbackViews.FeedbackAccepted accept(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID feedbackId, @RequestParam(required = false) Integer expectedRevision) {
        if (expectedRevision != null && expectedRevision < 1) {
            throw new FeedbackFailure(400, "INVALID_REQUEST", "无效的修订号。",
                    Map.of("fields", List.of("expectedRevision")));
        }
        return handling.accept(identity.accountId(), identity.accessLevel(), feedbackId,
                expectedRevision == null ? null : expectedRevision.longValue());
    }

    @GetMapping("/feedback-inbox")
    FeedbackViews.FeedbackInboxPage inbox(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        PageRequest paging = paging(page, size);
        return queries.inbox(identity.accountId(), identity.accessLevel(), stage(stage, 400, INBOX_STAGES),
                paging.page(), paging.size());
    }

    private PageRequest paging(Integer page, Integer size) {
        return PageRequest.parse(page, size, "updatedAt,desc", Set.of("updatedAt"), "updatedAt", paginationLimits);
    }

    private static FeedbackStage stage(String raw, int failureStatus, Set<FeedbackStage> allowed) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return FeedbackStage.fromWire(raw).filter(allowed::contains).orElseThrow(() -> new FeedbackFailure(
                failureStatus, "INVALID_REQUEST", "无效的阶段筛选。", Map.of("fields", List.of("stage"))));
    }

    private static void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey != null && idempotencyKey.length() > 200) {
            throw new FeedbackFailure(400, "INVALID_REQUEST", "无效的 Idempotency-Key 请求头。",
                    Map.of("fields", List.of(IDEMPOTENCY_KEY)));
        }
    }

    private static List<FeedbackCommands.RelatedMaterial> materials(List<RelatedMaterial> relatedMaterials) {
        if (relatedMaterials == null) {
            return List.of();
        }
        if (relatedMaterials.stream().anyMatch(java.util.Objects::isNull)) {
            throw FeedbackFailure.input("relatedMaterials");
        }
        return relatedMaterials.stream()
                .map(material -> new FeedbackCommands.RelatedMaterial(material.materialId(),
                        material.materialVersionId()))
                .toList();
    }

    record SubmitFeedbackRequest(String targetType, UUID targetId, String type, String description, UUID contentId,
            UUID courseId, List<RelatedMaterial> relatedMaterials, UUID materialOpenVisitId) { }

    record RelatedMaterial(UUID materialId, UUID materialVersionId) { }

    record AssignmentRequest(String action, String reason, Long expectedRevision, UUID assigneeId) { }

    record ConclusionRequest(String result, String basis, Boolean needRevision, Long expectedRevision) { }

    record DisputeRequest(String reason) { }
}
