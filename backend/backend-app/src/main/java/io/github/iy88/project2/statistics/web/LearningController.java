package io.github.iy88.project2.statistics.web;

import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.statistics.CourseStudentCounts;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.LearningVisits;
import io.github.iy88.project2.statistics.PersonalLearningRecords;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.format.annotation.DateTimeFormat;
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

/** Explicit access confirmation plus the participant counts and personal records of one account. */
@RestController
@RequestMapping("/api/v1")
public class LearningController {
    private final LearningVisits visits;
    private final CourseStudentCounts counts;
    private final PersonalLearningRecords records;

    public LearningController(LearningVisits visits, CourseStudentCounts counts, PersonalLearningRecords records) {
        this.visits = visits;
        this.counts = counts;
        this.records = records;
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

    @GetMapping("/me/learning-records")
    @ApiAccess(ApiAccess.Mode.SESSION)
    LearningViews.PersonalRecords learningRecords(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to) {
        return records.read(identity.accountId(), from, to);
    }

    @GetMapping("/courses/{courseId}/visit-count")
    @ApiAccess(ApiAccess.Mode.SESSION)
    CourseVisitCount courseVisitCount(@PathVariable UUID courseId) {
        LearningViews.CourseCounts snapshot = counts.courseCount(courseId);
        return new CourseVisitCount("course", courseId, snapshot.items().getFirst().studentCount(), snapshot.asOf());
    }

    @GetMapping("/sections/{sectionId}/visit-count")
    @ApiAccess(ApiAccess.Mode.SESSION)
    SectionVisitCount sectionVisitCount(@PathVariable UUID sectionId) {
        LearningViews.SectionStudentCounts snapshot = counts.sectionCounts(List.of(sectionId));
        return new SectionVisitCount("section", sectionId, snapshot.items().getFirst().studentCount(), snapshot.asOf());
    }

    record VisitInput(UUID visitId, UUID courseId, UUID contentId, UUID sectionId) {
    }

    record CourseVisitCount(String objectType, UUID objectId, long studentVisits, Instant asOf) {
    }

    record SectionVisitCount(String objectType, UUID objectId, long studentVisits, Instant asOf) {
    }
}
