package io.github.iy88.project2.statistics.web;

import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.statistics.CourseStudentCounts;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.LearningVisits;
import io.github.iy88.project2.statistics.RecentBrowsing;
import io.github.iy88.project2.statistics.RecentCourses;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Explicit access confirmation, participant counts and recent personal learning reads. */
@RestController
@RequestMapping("/api/v1")
public class LearningController {
    private final LearningVisits visits;
    private final CourseStudentCounts counts;
    private final LearningStatistics statistics;
    private final RecentCourses recentCourses;
    private final RecentBrowsing recentBrowsing;
    private final PaginationLimits limits;

    public LearningController(LearningVisits visits, CourseStudentCounts counts, LearningStatistics statistics,
            RecentCourses recentCourses, RecentBrowsing recentBrowsing, PaginationLimits limits) {
        this.visits = visits;
        this.counts = counts;
        this.statistics = statistics;
        this.recentCourses = recentCourses;
        this.recentBrowsing = recentBrowsing;
        this.limits = limits;
    }

    @PostMapping("/learning/visits")
    @ApiAccess(ApiAccess.Mode.SESSION)
    ResponseEntity<Void> confirm(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestBody VisitInput input) {
        if (input.visitId() == null || input.courseId() == null || input.contentId() == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid visit confirmation.");
        }
        visits.confirm(identity.accountId(), identity.accessLevel(),
                new LearningViews.VisitRequest(input.visitId(), input.courseId(), input.contentId(),
                        input.sectionId()));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me/recent-courses")
    @ApiAccess(ApiAccess.Mode.SESSION)
    LearningViews.RecentCourses recentCourses(@RequestAttribute(ApiAccess.IDENTITY) Identity identity) {
        return recentCourses.read(identity.accountId());
    }

    @GetMapping("/me/recent-browsing")
    @ApiAccess(ApiAccess.Mode.SESSION)
    LearningViews.RecentBrowsing recentBrowsing(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor) {
        return recentBrowsing.read(identity.accountId(), limits.resolve(limit), cursor);
    }

    @GetMapping("/courses/{courseId}/visit-count")
    @ApiAccess(ApiAccess.Mode.SESSION)
    VisitCount courseVisitCount(@PathVariable UUID courseId) {
        LearningViews.CourseCounts snapshot = counts.courseCount(courseId);
        return new VisitCount("course", courseId, snapshot.items().getFirst().studentCount(), snapshot.asOf());
    }

    @GetMapping("/sections/{sectionId}/visit-count")
    @ApiAccess(ApiAccess.Mode.SESSION)
    VisitCount sectionVisitCount(@PathVariable UUID sectionId) {
        LearningViews.StudentVisitCount snapshot = counts.sectionCount(sectionId);
        return new VisitCount("section", sectionId, snapshot.studentVisits(), snapshot.asOf());
    }

    @GetMapping("/materials/{materialId}/visit-count")
    @ApiAccess(ApiAccess.Mode.SESSION)
    VisitCount materialVisitCount(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID materialId) {
        LearningViews.StudentVisitCount snapshot = statistics.materialCount(identity.accountId(), materialId);
        return new VisitCount("material", materialId, snapshot.studentVisits(), snapshot.asOf());
    }

    record VisitInput(UUID visitId, UUID courseId, UUID contentId, UUID sectionId) {
    }

    record VisitCount(String objectType, UUID objectId, long studentVisits, Instant asOf) {
    }
}
