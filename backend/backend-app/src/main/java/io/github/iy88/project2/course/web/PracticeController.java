package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.course.PracticeService;
import io.github.iy88.project2.course.PracticeViews;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.LearningVisits;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class PracticeController {
    private final PracticeService practices;
    private final LearningVisits visits;
    private final PaginationLimits limits;

    public PracticeController(PracticeService practices, LearningVisits visits, PaginationLimits limits) {
        this.practices = practices;
        this.visits = visits;
        this.limits = limits;
    }

    @PutMapping("/courses/{courseId}/draft/practice")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftRevision edit(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId, @RequestBody PracticeViews.Edit body) {
        return practices.edit(CourseWebSupport.actor(identity), courseId, body);
    }

    @GetMapping("/courses/{courseId}/practice")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Paper read(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId, @RequestParam(required = false) UUID sectionId) {
        return practices.read(identity.accountId(), courseId, sectionId);
    }

    @PostMapping("/courses/{courseId}/practice/attempts")
    @ApiAccess(ApiAccess.Mode.SESSION)
    @Transactional
    public PracticeViews.Result submit(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId, @RequestBody PracticeViews.Submission body) {
        var result = practices.submit(identity.accountId(), courseId, body);
        var target = result.summary().target();
        visits.recordPractice(identity.accountId(), identity.accessLevel(), new LearningViews.VisitRequest(
                result.summary().attemptId(), courseId, target.contentId(), target.sectionId()),
                target.sectionId() == null ? "课程练习" : target.sectionTitle(), result.summary().recordedAt());
        return result;
    }

    @GetMapping("/me/practice-attempts/{attemptId}")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Result result(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID attemptId) {
        return practices.result(identity.accountId(), attemptId);
    }

    @GetMapping("/me/practices")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Page list(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(defaultValue = "false") boolean favorites,
            @RequestParam(required = false) UUID courseId, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return practices.list(identity.accountId(), favorites, CourseWebSupport.page(page), limits.resolve(size), courseId);
    }

    @PutMapping("/courses/{courseId}/practice/favorite")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Saved favorite(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId, @RequestBody PracticeViews.Favorite body) {
        return practices.setFavorite(identity.accountId(), courseId, body);
    }

    @GetMapping("/courses/{courseId}/favorite")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Saved courseFavorite(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId) {
        return practices.courseFavorite(identity.accountId(), courseId);
    }

    @PutMapping("/courses/{courseId}/favorite")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.Saved setCourseFavorite(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID courseId, @RequestBody PracticeViews.Saved body) {
        return practices.setCourseFavorite(identity.accountId(), courseId, body);
    }

    @GetMapping("/me/favorite-courses")
    @ApiAccess(ApiAccess.Mode.SESSION)
    PracticeViews.SavedPage courses(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return practices.courses(identity.accountId(), CourseWebSupport.page(page), limits.resolve(size));
    }
}
