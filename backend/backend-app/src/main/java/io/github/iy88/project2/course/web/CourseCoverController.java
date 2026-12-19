package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseCoverService;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.http.ApiAccess;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Cover upload, draft binding and short-lived private-object redirects. */
@RestController
@RequestMapping("/api/v1")
public class CourseCoverController {
    private static final CacheControl PRIVATE_NO_STORE = CacheControl.noStore().cachePrivate();
    private static final CacheControl PUBLIC_COVER_CACHE = CacheControl.maxAge(Duration.ofSeconds(60)).cachePublic();
    private final CourseCoverService covers;

    public CourseCoverController(CourseCoverService covers) {
        this.covers = covers;
    }

    @PostMapping("/courses/{courseId}/draft/cover-uploads")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    @ResponseStatus(HttpStatus.CREATED)
    CourseCoverService.UploadTicket issueUpload(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity, @PathVariable UUID courseId,
            @RequestBody CourseCoverService.UploadRequest request) {
        return covers.issueUpload(CourseWebSupport.actor(identity), courseId, request);
    }

    @PutMapping("/courses/{courseId}/draft/cover")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    CourseViews.DraftRevision saveCover(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @RequestBody CourseCoverService.CoverRequest request) {
        return covers.saveDraftCover(CourseWebSupport.actor(identity), courseId, request);
    }

    @GetMapping("/courses/{courseId}/covers/{contentId}")
    @ApiAccess(minimum = AccessLevel.TEACHER)
    ResponseEntity<Void> authorizedCover(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID contentId) {
        String url = covers.authorizedCoverUrl(CourseWebSupport.actor(identity), courseId, contentId);
        return redirect(url, PRIVATE_NO_STORE);
    }

    @GetMapping("/public/course-covers/{courseId}")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    ResponseEntity<Void> publicCover(@PathVariable UUID courseId) {
        return redirect(covers.publicCoverUrl(courseId), PUBLIC_COVER_CACHE);
    }

    private static ResponseEntity<Void> redirect(String url, CacheControl cacheControl) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url)).cacheControl(cacheControl).build();
    }
}
