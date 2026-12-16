package io.github.iy88.project2.search.http;

import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.search.query.SearchDtos;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public tag options. The concrete catalogue provider belongs to the course slice. */
@RestController
@RequestMapping("/api/v1")
public class PublicCourseTagController {
    private final ObjectProvider<PublicCourseTagPort> tags;
    private final PaginationLimits limits;

    public PublicCourseTagController(ObjectProvider<PublicCourseTagPort> tags, PaginationLimits limits) {
        this.tags = tags;
        this.limits = limits;
    }

    @GetMapping("/public/course-tags")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.PublicCourseTagPage list(@RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        int pageSize = limits.resolve(limit);
        PublicCourseTagPort port = tags.getIfAvailable();
        if (port == null) {
            throw unavailable();
        }
        PublicCourseTagPort.Page page;
        try {
            page = port.list(new PublicCourseTagPort.Filter(categoryId, cursor, pageSize));
        } catch (IllegalArgumentException invalid) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "课程标签参数或游标无效。");
        } catch (RuntimeException failure) {
            throw unavailable();
        }
        List<SearchDtos.PublicCourseTag> items = page.items().stream()
                .map(entry -> new SearchDtos.PublicCourseTag(entry.id(), entry.name()))
                .toList();
        String nextCursor = page.nextCursor();
        return new SearchDtos.PublicCourseTagPage(items,
                nextCursor == null || nextCursor.isBlank() ? null : nextCursor);
    }

    private static ApiFailure unavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "COURSE_DISCOVERY_UNAVAILABLE",
                "课程标签暂时不可用，请稍后重试。");
    }
}
