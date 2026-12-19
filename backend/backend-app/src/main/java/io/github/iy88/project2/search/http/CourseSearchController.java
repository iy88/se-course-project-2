package io.github.iy88.project2.search.http;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PageRequest;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.search.query.CourseDiscoveryService;
import io.github.iy88.project2.search.query.CourseSearchService;
import io.github.iy88.project2.search.query.SearchActorContext;
import io.github.iy88.project2.search.query.SearchDtos;
import io.github.iy88.project2.search.query.SearchExceptions;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CourseSearchController {
    private final CourseSearchService search;
    private final CourseDiscoveryService discovery;
    private final PaginationLimits limits;

    public CourseSearchController(CourseSearchService search, CourseDiscoveryService discovery,
            PaginationLimits limits) {
        this.search = search;
        this.discovery = discovery;
        this.limits = limits;
    }

    @GetMapping("/public/course-categories")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.CategoryList categories() {
        try {
            return discovery.categories();
        } catch (SearchExceptions.DiscoveryUnavailable unavailable) {
            throw discoveryUnavailable();
        }
    }

    @GetMapping("/public/course-discovery")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    public SearchDtos.DiscoveryPage discover(@RequestParam UUID categoryId,
            @RequestParam(required = false) Integer limit) {
        try {
            return discovery.discover(categoryId, limits.resolve(limit));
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
            @RequestHeader(name = "X-Course-Index-Version", required = false) String indexVersion) {
        if (keyword != null && !keyword.isBlank()) {
            return keywordPublicSearch(categoryId, tagIds, keyword, cursor, limit, page, size, indexVersion);
        }
        if (page != null || size != null) {
            throw invalid("Directory browsing uses cursor and limit.");
        }
        try {
            return search.publicBrowse(categoryId, tagIds, cursor, limits.resolve(limit));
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
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestHeader(name = "X-Course-Index-Version", required = false) String indexVersion,
            HttpServletRequest request) {
        PageRequest paging = PageRequest.parse(page, size, null, Set.of("courseId"), "courseId", limits);
        var identity = (SessionAccess.Identity) request.getAttribute(ApiAccess.IDENTITY);
        if (identity == null) {
            throw new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        if (keyword != null && !keyword.isBlank()) {
            try {
                return SearchActorContext.withActor(ModelBudgetPort.Actor.account(identity.accountId()),
                        () -> search.sessionSearch(categoryId, tagIds, keyword, paging.page(), paging.size(),
                                indexVersion));
            } catch (SearchExceptions.InvalidSearchRequest invalid) {
                throw invalidRequest(invalid);
            } catch (SearchExceptions.ModelBudgetExceeded exceeded) {
                throw budgetExceeded(exceeded);
            } catch (SearchExceptions.ModelBudgetConcurrencyLimited limited) {
                throw budgetConcurrencyLimited();
            } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
                throw searchUnavailable();
            }
        }
        try {
            return search.sessionBrowse(categoryId, tagIds, paging.page(), paging.size());
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw invalidRequest(invalid);
        } catch (SearchExceptions.ModelBudgetExceeded exceeded) {
            throw budgetExceeded(exceeded);
        } catch (SearchExceptions.ModelBudgetConcurrencyLimited limited) {
            throw budgetConcurrencyLimited();
        } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
            throw searchUnavailable();
        }
    }

    private Object keywordPublicSearch(UUID categoryId, List<UUID> tagIds, String keyword, String cursor,
            Integer limit, Integer page, Integer size, String indexVersion) {
        if (cursor != null || limit != null) {
            throw invalid("Keyword search uses page and size.");
        }
        PageRequest paging = PageRequest.parse(page, size, null, Set.of("courseId"), "courseId", limits);
        try {
            return search.publicSearch(categoryId, tagIds, keyword, paging.page(), paging.size(),
                    indexVersion);
        } catch (SearchExceptions.InvalidSearchRequest invalid) {
            throw invalidRequest(invalid);
        } catch (SearchExceptions.ModelBudgetExceeded exceeded) {
            throw budgetExceeded(exceeded);
        } catch (SearchExceptions.ModelBudgetConcurrencyLimited limited) {
            throw budgetConcurrencyLimited();
        } catch (SearchExceptions.SearchUnavailable | SearchExceptions.DiscoveryUnavailable unavailable) {
            throw searchUnavailable();
        }
    }

    private static ApiFailure invalid(String message) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    private static ApiFailure invalidRequest(SearchExceptions.InvalidSearchRequest invalid) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", invalid.getMessage());
    }

    private static ApiFailure discoveryUnavailable() {
        return new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "COURSE_DISCOVERY_UNAVAILABLE",
                "课程目录暂时不可用，请稍后重试。");
    }

    private static ApiFailure searchUnavailable() {
        return new ApiFailure(HttpStatus.INTERNAL_SERVER_ERROR, "COURSE_SEARCH_UNAVAILABLE",
                "暂时无法搜索课程，请重试。");
    }

    private static ApiFailure budgetExceeded(SearchExceptions.ModelBudgetExceeded exceeded) {
        return new ApiFailure(HttpStatus.TOO_MANY_REQUESTS, "MODEL_BUDGET_EXCEEDED",
                "模型调用额度已用完，请稍后重试。", null, exceeded.retryAfterSeconds());
    }

    private static ApiFailure budgetConcurrencyLimited() {
        return new ApiFailure(HttpStatus.TOO_MANY_REQUESTS, "MODEL_BUDGET_CONCURRENCY_LIMITED",
                "模型调用并发额度已满，请稍后重试。");
    }
}
