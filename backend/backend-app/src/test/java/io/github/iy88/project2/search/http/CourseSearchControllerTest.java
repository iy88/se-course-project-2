package io.github.iy88.project2.search.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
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
import org.springframework.beans.factory.ObjectProvider;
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
        ObjectProvider<CourseSearchService> searchProvider = mock(ObjectProvider.class);
        ObjectProvider<CourseDiscoveryService> discoveryProvider = mock(ObjectProvider.class);
        ObjectProvider<SessionAccess> sessionProvider = mock(ObjectProvider.class);
        when(searchProvider.getIfAvailable()).thenReturn(search);
        when(discoveryProvider.getIfAvailable()).thenReturn(discovery);
        when(sessionProvider.getIfAvailable()).thenReturn(sessions);
        var controller = new CourseSearchController(searchProvider, discoveryProvider, new PaginationLimits(50));
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiErrorAdvice())
                .addFilters(new RequestCorrelation()).addInterceptors(new ApiSecurity(sessionProvider)).build();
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
    void aRequiredSearchDependencyFailureIsA500WithoutPartialItems() throws Exception {
        when(search.publicSearch(any(), any(), any(), any(), anyInt()))
                .thenThrow(new SearchExceptions.SearchUnavailable());
        mvc.perform(get("/api/v1/public/courses").param("keyword", "图"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("COURSE_SEARCH_UNAVAILABLE"))
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void emptyKeywordBrowseFailureIsUnavailableInsteadOfAnEmptySuccess() throws Exception {
        when(search.publicSearch(any(), any(), any(), any(), anyInt()))
                .thenThrow(new SearchExceptions.SearchUnavailable());
        mvc.perform(get("/api/v1/public/courses").param("keyword", " "))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COURSE_DISCOVERY_UNAVAILABLE"));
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
        when(search.sessionSearch(any(), any(), any(), anyInt(), anyInt())).thenReturn(
                new SearchDtos.SessionPage(List.of(), 1, 20, 0, false));
        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")).param("size", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/courses").cookie(new jakarta.servlet.http.Cookie(
                        SessionAccess.SESSION_COOKIE, "session-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }
}
