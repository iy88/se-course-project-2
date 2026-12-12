package io.github.iy88.project2.search.http;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PageRequest;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.search.query.CourseDiscoveryService;
import io.github.iy88.project2.search.query.CourseSearchService;
import io.github.iy88.project2.search.query.SearchDtos;
import io.github.iy88.project2.search.query.SearchExceptions;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseSearchController {
    private final ObjectProvider<CourseSearchService> search;
    private final ObjectProvider<CourseDiscoveryService> discovery;
    private final PaginationLimits limits;

    public CourseSearchController(ObjectProvider<CourseSearchService> search,
            ObjectProvider<CourseDiscoveryService> discovery, PaginationLimits limits) {
        this.search = search;
        this.discovery = discovery;
        this.limits = limits;
    }

    @GetMapping("/public/course-categories")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.CategoryList categories() {
        try {
            return requireDiscovery().categories();
        } catch (SearchExceptions.DiscoveryUnavailable unavailable) {
            throw discoveryUnavailable();
        }
    }

    @GetMapping("/public/course-discovery")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.DiscoveryPage discover(@RequestParam UUID categoryId,
            @RequestParam(required = false) Integer limit) {
        try {
            return requireDiscovery().discover(categoryId, limits.resolve(limit));
        } catch (SearchExceptions.DiscoveryUnavailable unavailable) {
            throw discoveryUnavailable();
        }
    }

    @GetMapping("/public/courses")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.PublicPage publicSearch(@RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) List<UUID> tagIds,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        try {
            return requireSearch().publicSearch(categoryId, tagIds, keyword, cursor, limits.resolve(limit));
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", invalid.getMessage());
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            if (keyword == null || keyword.isBlank()) {
                throw discoveryUnavailable();
            }
            throw searchUnavailable();
        } catch (SearchExceptions.DiscoveryUnavailable unavailable) {
            throw discoveryUnavailable();
        }
    }

    @GetMapping("/courses")
    @ApiAccess(value = ApiAccess.Mode.SESSION, minimum = AccessLevel.STUDENT)
    public SearchDtos.SessionPage sessionSearch(@RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) List<UUID> tagIds,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, HttpServletRequest request) {
        PageRequest paging = PageRequest.parse(page, size, null, Set.of("courseId"), "courseId", limits);
        if (request.getAttribute(ApiAccess.IDENTITY) == null) {
            throw new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        try {
            return requireSearch().sessionSearch(categoryId, tagIds, keyword, paging.page(), paging.size());
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", invalid.getMessage());
        } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
            throw searchUnavailable();
        }
    }

    private CourseSearchService requireSearch() {
        CourseSearchService service = search.getIfAvailable();
        if (service == null) {
            throw searchUnavailable();
        }
        return service;
    }

    private CourseDiscoveryService requireDiscovery() {
        CourseDiscoveryService service = discovery.getIfAvailable();
        if (service == null) {
            throw discoveryUnavailable();
        }
        return service;
    }

    private static ApiFailure discoveryUnavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "COURSE_DISCOVERY_UNAVAILABLE",
                "课程目录暂时不可用，请稍后重试。");
    }

    private static ApiFailure searchUnavailable() {
        return new ApiFailure(HttpStatus.INTERNAL_SERVER_ERROR, "COURSE_SEARCH_UNAVAILABLE",
                "暂时无法搜索课程，请重试。");
    }
}
