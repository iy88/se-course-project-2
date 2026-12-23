package io.github.iy88.project2.search.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.search.query.CourseDiscoveryService;
import io.github.iy88.project2.search.query.CourseSearchService;
import io.github.iy88.project2.search.query.SearchDtos;
import io.github.iy88.project2.search.query.SearchExceptions;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CourseSearchControllerTest {
    private CourseSearchService search;
    private CourseDiscoveryService discovery;
    private SessionAccess sessions;
    private MockMvc mvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        search = mock(CourseSearchService.class);
        discovery = mock(CourseDiscoveryService.class);
        sessions = mock(SessionAccess.class);
        var controller = new CourseSearchController(search, discovery, new PaginationLimits(50));
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiErrorAdvice())
                .addFilters(new RequestCorrelation()).addInterceptors(new ApiSecurity(sessions)).build();
    }

    @Test
    void publicCategoriesUseThePublicWireShape() throws Exception {
        when(discovery.categories()).thenReturn(new SearchDtos.CategoryList(List.of(
                new SearchDtos.CourseCategory(UUID.randomUUID(), "计算机"))));
        mvc.perform(get("/api/v1/public/course-categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("计算机"));
    }

    @Test
    void discoveryRejectsALimitAboveTheSharedMaximum() throws Exception {
        mvc.perform(get("/api/v1/public/course-discovery").param("categoryId", UUID.randomUUID().toString())
                        .param("limit", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void publicKeywordSearchReturnsASnapshotPage() throws Exception {
        UUID courseId = UUID.randomUUID();
        when(search.publicSearch(any(), any(), any(), anyInt(), anyInt(), any())).thenReturn(
                new SearchDtos.PublicSearchPage(List.of(new SearchDtos.PublicCourse(courseId, "课程", "简介",
                        new SearchDtos.CourseCategory(UUID.randomUUID(), "计算机"), List.of(), null, null)),
                        1, 20, 1, false, "gtest:1", SearchDtos.PageResetReason.INDEX_VERSION_CHANGED));

        mvc.perform(get("/api/v1/public/courses").param("keyword", "图").param("page", "1").param("size", "20")
                        .header("X-Course-Index-Version", "gtest:0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].courseId").value(courseId.toString()))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.indexVersion").value("gtest:1"))
                .andExpect(jsonPath("$.pageResetReason").value("INDEX_VERSION_CHANGED"))
                .andExpect(jsonPath("$.searchId").doesNotExist());
        verify(search).publicSearch(any(), any(), any(), anyInt(), anyInt(), eq("gtest:0"));
    }

    @Test
    void keywordSearchReportsTheServedPageAndCurrentIndexVersion() throws Exception {
        when(search.publicSearch(any(), any(), any(), anyInt(), anyInt(), any())).thenReturn(
                new SearchDtos.PublicSearchPage(List.of(), 1, 20, 0, false, "gtest:2",
                        SearchDtos.PageResetReason.MISSING_INDEX_VERSION));

        mvc.perform(get("/api/v1/public/courses").param("keyword", "图").param("page", "3")
                        .param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.indexVersion").value("gtest:2"))
                .andExpect(jsonPath("$.pageResetReason").value("MISSING_INDEX_VERSION"))
                .andExpect(jsonPath("$.searchId").doesNotExist());
        verify(search).publicSearch(any(), any(), any(), eq(3), eq(20), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void anEmptyKeywordIgnoresTheIndexVersionHeader() throws Exception {
        when(search.publicBrowse(any(), any(), any(), anyInt())).thenReturn(
                new SearchDtos.PublicPage(List.of(), null));

        mvc.perform(get("/api/v1/public/courses").param("keyword", " ")
                        .header("X-Course-Index-Version", "gtest:0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.indexVersion").doesNotExist())
                .andExpect(jsonPath("$.pageResetReason").doesNotExist())
                .andExpect(jsonPath("$.searchId").doesNotExist());
        verify(search).publicBrowse(any(), any(), any(), anyInt());
        verify(search, never()).publicSearch(any(), any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void publicSearchRejectsInvalidCursorLimitPageAndOutOfRangeSnapshotRequests() throws Exception {
        mvc.perform(get("/api/v1/public/courses").param("keyword", "图").param("cursor", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/public/courses").param("keyword", "图").param("limit", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/public/courses").param("keyword", " ").param("page", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        when(search.publicSearch(any(), any(), any(), anyInt(), anyInt(), any()))
                .thenThrow(new SearchExceptions.InvalidSearchRequest(
                        "The requested search page is outside the result."));
        mvc.perform(get("/api/v1/public/courses").param("keyword", "图").param("page", "3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
    @Test
    void aRequiredSearchDependencyFailureIsA500WithoutPartialItems() throws Exception {
        when(search.publicSearch(any(), any(), any(), anyInt(), anyInt(), any()))
                .thenThrow(new SearchExceptions.SearchUnavailable());
        mvc.perform(get("/api/v1/public/courses").param("keyword", "图"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("COURSE_SEARCH_UNAVAILABLE"))
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void emptyKeywordBrowseFailureIsUnavailableInsteadOfAnEmptySuccess() throws Exception {
        when(search.publicBrowse(any(), any(), any(), anyInt()))
                .thenThrow(new SearchExceptions.SearchUnavailable());
        mvc.perform(get("/api/v1/public/courses").param("keyword", " "))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COURSE_DISCOVERY_UNAVAILABLE"));
    }

    @Test
    void publicDirectoryRejectsAnInvalidCursor() throws Exception {
        when(search.publicBrowse(any(), any(), eq("!"), anyInt()))
                .thenThrow(new SearchExceptions.InvalidSearchRequest("Invalid cursor."));

        mvc.perform(get("/api/v1/public/courses").param("cursor", "!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void sessionSearchRequiresACurrentSession() throws Exception {
        mvc.perform(get("/api/v1/courses"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void sessionSearchUsesTheSharedPaginationLimit() throws Exception {
        UUID account = UUID.randomUUID();
        when(sessions.resolve("session-token")).thenReturn(java.util.Optional.of(
                new SessionAccess.Identity(account, AccessLevel.STUDENT)));
        when(search.sessionBrowse(any(), any(), anyInt(), anyInt())).thenReturn(
                new SearchDtos.SessionPage(List.of(), 1, 20, 0, false, null, null));
        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("size", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("keyword", "图").param("size", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token"))
                        .header("X-Course-Index-Version", "gtest:0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.indexVersion").doesNotExist())
                .andExpect(jsonPath("$.pageResetReason").doesNotExist())
                .andExpect(jsonPath("$.searchId").doesNotExist());
        verify(search).sessionBrowse(any(), any(), anyInt(), anyInt());
    }

    @Test
    void sessionKeywordSearchReturnsTheSharedPageShape() throws Exception {
        UUID account = UUID.randomUUID();
        when(sessions.resolve("session-token")).thenReturn(java.util.Optional.of(
                new SessionAccess.Identity(account, AccessLevel.STUDENT)));
        when(search.sessionSearch(any(), any(), any(), anyInt(), anyInt(), any())).thenReturn(
                new SearchDtos.SessionPage(List.of(), 1, 20, 0, false, "gtest:1",
                        SearchDtos.PageResetReason.INDEX_VERSION_CHANGED));

        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("keyword", "图")
                        .header("X-Course-Index-Version", "gtest:0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.indexVersion").value("gtest:1"))
                .andExpect(jsonPath("$.pageResetReason").value("INDEX_VERSION_CHANGED"))
                .andExpect(jsonPath("$.searchId").doesNotExist());
        verify(search).sessionSearch(any(), any(), any(), anyInt(), anyInt(), eq("gtest:0"));
    }

    @Test
    void sessionBudgetExhaustionIsABusiness429WithReadableMessageAndRetryAfter() throws Exception {
        UUID account = UUID.randomUUID();
        when(sessions.resolve("session-token")).thenReturn(java.util.Optional.of(
                new SessionAccess.Identity(account, AccessLevel.STUDENT)));
        when(search.sessionSearch(any(), any(), any(), anyInt(), anyInt(), any()))
                .thenThrow(new SearchExceptions.ModelBudgetExceeded(
                        java.time.Instant.now().plusSeconds(30), 30L));

        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("keyword", "图"))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Retry-After", "30"))
                .andExpect(jsonPath("$.code").value("MODEL_BUDGET_EXCEEDED"))
                .andExpect(jsonPath("$.message").value("模型调用额度已用完，请稍后重试。"));
    }

    @Test
    void sessionBudgetConcurrencyLimitIsABusiness429() throws Exception {
        UUID account = UUID.randomUUID();
        when(sessions.resolve("session-token")).thenReturn(java.util.Optional.of(
                new SessionAccess.Identity(account, AccessLevel.STUDENT)));
        when(search.sessionSearch(any(), any(), any(), anyInt(), anyInt(), any()))
                .thenThrow(new SearchExceptions.ModelBudgetConcurrencyLimited());

        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("keyword", "图"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("MODEL_BUDGET_CONCURRENCY_LIMITED"))
                .andExpect(jsonPath("$.message").value("模型调用并发额度已满，请稍后重试。"));
    }
}
