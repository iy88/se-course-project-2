package io.github.iy88.project2.material.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.material.admin.MaterialAdmin;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.review.MaterialReviews;
import io.github.iy88.project2.material.version.MaterialVersions;
import io.github.iy88.project2.material.workbench.MaterialWorkbench;

import java.time.Clock;
import java.time.Instant;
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
import org.springframework.web.bind.annotation.RestController;

/** Workbench, review queue, review decision, publication retry and administrator governance. */
@RestController
@RequestMapping("/api/v1")
@MaterialApi
public class MaterialManagementController {
    private final MaterialWorkbench workbench;
    private final MaterialVersions versions;
    private final MaterialReviews reviews;
    private final MaterialAdmin admin;
    private final PaginationLimits limits;
    private final Clock clock;

    public MaterialManagementController(MaterialWorkbench workbench, MaterialVersions versions,
            MaterialReviews reviews, MaterialAdmin admin, PaginationLimits limits, Clock clock) {
        this.workbench = workbench;
        this.versions = versions;
        this.reviews = reviews;
        this.admin = admin;
        this.limits = limits;
        this.clock = clock;
    }

    @GetMapping("/materials/management")
    public MaterialViews.WorkbenchPage listManaged(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) MaterialVersionStatus status) {
        return workbench.listManaged(identity.accountId(), admin(identity), keyword, status,
                MaterialPages.parse(page, size, limits));
    }

    @GetMapping("/admin/material-reviews")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public MaterialViews.WorkbenchPage reviewQueue(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) MaterialVersionStatus status) {
        return workbench.reviewQueue(keyword, status, MaterialPages.parse(page, size, limits));
    }

    @PostMapping("/material-reviews/{versionId}/decision")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public MaterialViews.Management decide(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID versionId, @RequestBody ReviewDecisionRequest request) {
        return reviews.decide(identity.accountId(), "ADMIN", versionId, request.decision(), request.reason(),
                request.visibleReasonSummary(), now());
    }

    @GetMapping("/materials/{materialId}/management")
    public MaterialViews.Management management(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId) {
        return versions.management(identity.accountId(), admin(identity), materialId);
    }

    @PutMapping("/materials/{materialId}/maintainer")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public MaterialViews.Maintainer changeMaintainer(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestBody MaintainerChange request) {
        return admin.changeMaintainer(identity.accountId(), materialId, request.accountId(), request.reason(),
                now());
    }

    @PutMapping("/materials/{materialId}/restriction")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public MaterialViews.Restriction restrict(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestBody RestrictionUpdate request) {
        return admin.restrict(identity.accountId(), materialId, request.restrictNewBinding(), now());
    }

    @PostMapping("/admin/material-publications/{versionId}/retry")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public ResponseEntity<MaterialViews.PublicationRetry> retryPublication(
            @PathVariable UUID versionId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(reviews.requestRetry(versionId, idempotencyKey, now()));
    }

    @GetMapping("/courses/{courseId}/draft/material-options")
    public MaterialViews.PickerPage picker(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestParam UUID contentId, @RequestParam long draftRevision,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return workbench.picker(identity.accountId(), admin(identity), courseId, contentId, draftRevision,
                keyword, MaterialPages.parse(page, size, limits));
    }

    static boolean admin(SessionAccess.Identity identity) {
        return identity.accessLevel() == AccessLevel.ADMIN;
    }

    private Instant now() {
        return clock.instant();
    }

    public record ReviewDecisionRequest(String decision, String reason, String visibleReasonSummary) { }

    public record MaintainerChange(UUID accountId, String reason) { }

    public record RestrictionUpdate(boolean restrictNewBinding) { }
}
