package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseAuthoringService;
import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseReviewController {
    private final CourseReviewService reviews;
    private final CourseAuthoringService authoring;
    private final PaginationLimits limits;

    public CourseReviewController(CourseReviewService reviews, CourseAuthoringService authoring,
            PaginationLimits limits) {
        this.reviews = reviews;
        this.authoring = authoring;
        this.limits = limits;
    }

    @PostMapping("/courses/{courseId}/review-requests")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    @ResponseStatus(HttpStatus.CREATED)
    CourseViews.ReviewRequestView submit(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseReviewService.Submission request) {
        return reviews.submit(CourseWebSupport.actor(identity), courseId, request);
    }

    @PostMapping("/courses/{courseId}/offline-requests")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    @ResponseStatus(HttpStatus.CREATED)
    CourseViews.ReviewRequestView submitOffline(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseReviewService.OfflineSubmission request) {
        return reviews.submitOffline(CourseWebSupport.actor(identity), courseId, request);
    }

    @PostMapping("/review-requests/{requestId}/decisions")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    CourseViews.ReviewRequestView decide(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID requestId, @RequestBody CourseReviewService.Decision request) {
        return reviews.decide(CourseWebSupport.actor(identity), requestId, request);
    }

    @PostMapping("/review-requests/{requestId}/withdraw")
    @ApiAccess(minimum = AccessLevel.PENDING_TEACHER)
    CourseViews.ReviewRequestView withdraw(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID requestId) {
        return reviews.withdraw(CourseWebSupport.actor(identity), requestId);
    }

    @GetMapping("/admin/course-review-requests")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    CourseViews.ReviewQueuePage queue(@RequestParam(required = false) String type,
            @RequestParam(required = false) String status, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return reviews.queue(type, status, CourseWebSupport.page(page), CourseWebSupport.size(limits, size));
    }

    @GetMapping("/admin/course-review-requests/{requestId}")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    CourseViews.FrozenReviewDetails detail(@PathVariable UUID requestId) {
        return reviews.detail(requestId);
    }

    @PostMapping("/admin/course-publications/{contentId}/retry")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    ResponseEntity<CourseViews.PublicationRetryAccepted> retry(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity, @PathVariable UUID contentId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(reviews.retry(CourseWebSupport.actor(identity), contentId, idempotencyKey));
    }

    @PutMapping("/admin/course-taxonomy/{directoryId}")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    CourseViews.TaxonomyEntry manageTaxonomy(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID directoryId, @RequestParam String kind,
            @RequestBody CourseAuthoringService.AdminDirectoryRequest request) {
        if (!"category".equals(kind) && !"tag".equals(kind)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "kind must be category or tag.");
        }
        return authoring.manageDirectory(CourseWebSupport.actor(identity), kind, directoryId, request);
    }
}
