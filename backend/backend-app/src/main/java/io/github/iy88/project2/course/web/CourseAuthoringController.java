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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseAuthoringController {
    private final CourseAuthoringService authoring;
    private final CourseReviewService reviews;
    private final PaginationLimits limits;

    public CourseAuthoringController(CourseAuthoringService authoring, CourseReviewService reviews,
            PaginationLimits limits) {
        this.authoring = authoring;
        this.reviews = reviews;
        this.limits = limits;
    }

    @PostMapping("/courses")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    @ResponseStatus(HttpStatus.CREATED)
    CourseViews.CreatedCourseDraft create(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestBody CourseAuthoringService.CreateRequest request) {
        return authoring.create(CourseWebSupport.actor(identity), request);
    }

    @GetMapping("/me/courses")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.CourseAuthoringPage listMine(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return authoring.listMine(CourseWebSupport.actor(identity), keyword, CourseWebSupport.page(page),
                CourseWebSupport.size(limits, size));
    }

    @GetMapping("/admin/courses")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    CourseViews.AdminCoursePage listAll(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return authoring.listAll(CourseWebSupport.actor(identity), keyword, CourseWebSupport.page(page),
                CourseWebSupport.size(limits, size));
    }

    @GetMapping("/courses/{courseId}/draft")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.CourseDraftView getDraft(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId) {
        return authoring.getDraft(CourseWebSupport.actor(identity), courseId);
    }

    @PutMapping("/courses/{courseId}/draft")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftRevision saveMetadata(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseAuthoringService.MetadataRequest request) {
        return authoring.saveMetadata(CourseWebSupport.actor(identity), courseId, request);
    }

    @PostMapping("/courses/{courseId}/draft/materials")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    @ResponseStatus(HttpStatus.CREATED)
    CourseViews.CreatedDraftMaterial createDraftMaterial(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity, @PathVariable UUID courseId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CourseAuthoringService.DraftMaterialRequest request) {
        return authoring.createDraftMaterial(CourseWebSupport.actor(identity), courseId, request,
                optionalKey(idempotencyKey));
    }

    private static UUID optionalKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The idempotency key is not valid.");
        }
    }

    @PutMapping("/courses/{courseId}/draft/structure")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftStructureView saveStructure(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseAuthoringService.StructureRequest request) {
        return authoring.saveStructure(CourseWebSupport.actor(identity), courseId, request);
    }

    @PutMapping("/courses/{courseId}/draft/bindings")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftBindingsView saveBindings(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseAuthoringService.BindingsRequest request) {
        return authoring.saveBindings(CourseWebSupport.actor(identity), courseId, request);
    }

    @GetMapping("/courses/{courseId}/draft/sections/{sectionId}/body")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftSectionBody getBody(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID sectionId) {
        return authoring.getDraftSectionBody(CourseWebSupport.actor(identity), courseId, sectionId);
    }

    @PutMapping("/courses/{courseId}/draft/sections/{sectionId}/body")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftSectionBody saveBody(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID sectionId,
            @RequestBody CourseAuthoringService.BodyRequest request) {
        return authoring.saveSectionBody(CourseWebSupport.actor(identity), courseId, sectionId, request);
    }

    @GetMapping("/courses/{courseId}/draft/taxonomy")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.TaxonomyView getTaxonomy(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId) {
        return authoring.getTaxonomy(CourseWebSupport.actor(identity), courseId);
    }

    @PutMapping("/courses/{courseId}/draft/taxonomy")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.TaxonomyView saveTaxonomy(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseAuthoringService.TaxonomyRequest request) {
        return authoring.saveTaxonomy(CourseWebSupport.actor(identity), courseId, request);
    }

    @GetMapping("/course-taxonomy")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.TaxonomyPage listTaxonomy(@RequestParam String kind, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        if (!"category".equals(kind) && !"tag".equals(kind)) {
            throw new io.github.iy88.project2.http.ApiFailure(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "INVALID_REQUEST", "kind must be category or tag.");
        }
        return authoring.listTaxonomy(kind, keyword, CourseWebSupport.page(page), CourseWebSupport.size(limits, size));
    }

    @PutMapping("/courses/{courseId}/maintainers")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.MaintainersView changeMaintainers(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity, @PathVariable UUID courseId,
            @RequestBody CourseAuthoringService.MaintainerRequest request) {
        return authoring.changeMaintainers(CourseWebSupport.actor(identity), courseId, request);
    }

    @GetMapping("/courses/{courseId}/snapshots")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.SnapshotPage snapshots(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return reviews.snapshots(CourseWebSupport.actor(identity), courseId, CourseWebSupport.page(page),
                CourseWebSupport.size(limits, size));
    }

    @GetMapping("/courses/{courseId}/snapshots/{snapshotId}")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.SnapshotDetails snapshot(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID snapshotId) {
        return reviews.snapshotDetails(CourseWebSupport.actor(identity), courseId, snapshotId);
    }
}
