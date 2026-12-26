package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.CourseReadService;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseReadController {
    private static final CacheControl PRIVATE_NO_STORE = CacheControl.noStore().cachePrivate();
    private final CourseReadService reads;
    private final PaginationLimits limits;

    public CourseReadController(CourseReadService reads, PaginationLimits limits) {
        this.reads = reads;
        this.limits = limits;
    }

    @GetMapping("/courses/{courseId}")
    @ApiAccess(minimum = AccessLevel.PENDING_TEACHER)
    CourseViews.CourseDetail getCourse(@PathVariable UUID courseId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) CourseViews.MaterialScope materialScope,
            @RequestParam(required = false) String mediaType,
            @RequestParam(required = false) UUID materialVersionId) {
        return reads.getCourse(courseId, CourseWebSupport.page(page), CourseWebSupport.size(limits, size),
                materialScope, mediaType, materialVersionId);
    }

    @GetMapping("/courses/{courseId}/toc")
    @ApiAccess(minimum = AccessLevel.PENDING_TEACHER)
    CourseViews.CourseOutline getToc(@PathVariable UUID courseId) {
        return reads.getToc(courseId);
    }

    @GetMapping("/courses/{courseId}/sections/{sectionId}")
    @ApiAccess(minimum = AccessLevel.PENDING_TEACHER)
    ResponseEntity<Object> getSection(@PathVariable UUID courseId, @PathVariable UUID sectionId,
            @RequestParam(required = false) UUID contentId, @RequestParam(required = false) Integer maxBytes,
            @RequestParam(required = false, defaultValue = "false") boolean validateOnly) {
        Object result = reads.getSection(courseId, sectionId, contentId, maxBytes, validateOnly);
        if (validateOnly) {
            return ResponseEntity.noContent().cacheControl(PRIVATE_NO_STORE).build();
        }
        return ResponseEntity.ok().cacheControl(PRIVATE_NO_STORE).body(result);
    }
}
