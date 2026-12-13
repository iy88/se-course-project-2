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
    public Object publicSearch(@RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) List<UUID> tagIds,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) UUID searchId) {
        if (keyword != null && !keyword.isBlank()) {
            return keywordPublicSearch(categoryId, tagIds, keyword, cursor, limit, page, size, searchId);
        }
        if (searchId != null) {
            throw invalid("A searchId is only valid for keyword search.");
        }
        if (page != null || size != null) {
            throw invalid("Directory browsing uses cursor and limit.");
        }
        try {
            return requireSearch().publicBrowse(categoryId, tagIds, cursor, limits.resolve(limit));
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw invalidRequest(invalid);
        } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
            throw discoveryUnavailable();
        }
    }

    @GetMapping("/courses")
    @ApiAccess(value = ApiAccess.Mode.SESSION, minimum = AccessLevel.STUDENT)
    public SearchDtos.SessionPage sessionSearch(@RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) List<UUID> tagIds,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) UUID searchId, HttpServletRequest request) {
        PageRequest paging = PageRequest.parse(page, size, null, Set.of("courseId"), "courseId", limits);
        if (request.getAttribute(ApiAccess.IDENTITY) == null) {
            throw new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        if (keyword != null && !keyword.isBlank()) {
            if (cursor != null || limit != null) {
                throw invalid("Keyword search uses page and size.");
            }
            try {
                return requireSearch().sessionSearch(categoryId, tagIds, keyword, paging.page(), paging.size(),
                        searchId);
            } catch (SearchExceptions.InvalidSearchRequest invalid) {
                throw invalidRequest(invalid);
            } catch (SearchExceptions.SearchSnapshotExpired expired) {
                throw snapshotExpired();
            } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
                throw searchUnavailable();
            }
        }
        if (searchId != null) {
            throw invalid("A searchId is only valid for keyword search.");
        }
        if (cursor != null || limit != null) {
            throw invalid("Directory browsing uses page and size.");
        }
        try {
            return requireSearch().sessionBrowse(categoryId, tagIds, paging.page(), paging.size());
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw invalidRequest(invalid);
        } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
            throw searchUnavailable();
        }
    }

    private Object keywordPublicSearch(UUID categoryId, List<UUID> tagIds, String keyword, String cursor,
            Integer limit, Integer page, Integer size, UUID searchId) {
        if (cursor != null || limit != null) {
            throw invalid("Keyword search uses page and size.");
        }
        PageRequest paging = PageRequest.parse(page, size, null, Set.of("courseId"), "courseId", limits);
        try {
            return requireSearch().publicSearch(categoryId, tagIds, keyword, paging.page(), paging.size(), searchId);
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw invalidRequest(invalid);
        } catch (SearchExceptions.SearchSnapshotExpired expired) {
            throw snapshotExpired();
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

    private static ApiFailure invalid(String message) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    private static ApiFailure invalidRequest(SearchExceptions.InvalidSearchRequest invalid) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", invalid.getMessage());
    }

    private static ApiFailure snapshotExpired() {
        return new ApiFailure(HttpStatus.GONE, "SEARCH_SNAPSHOT_EXPIRED",
                "搜索结果已失效，请重新搜索。");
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
