package io.github.iy88.project2.statistics.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.modelusage.ModelUsageController;
import io.github.iy88.project2.modelusage.ModelUsageQueries;
import io.github.iy88.project2.statistics.CourseStudentCounts;
import io.github.iy88.project2.statistics.LearningFailure;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.LearningVisits;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.RecentBrowsing;
import io.github.iy88.project2.statistics.RecentCourses;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LearningHttpTest {
    private static final String ORIGIN = "https://admin.example.test";

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final LearningVisits visits = mock(LearningVisits.class);
    private final CourseStudentCounts counts = mock(CourseStudentCounts.class);
    private final LearningStatistics statistics = mock(LearningStatistics.class);
    private final RecentCourses recentCourses = mock(RecentCourses.class);
    private final RecentBrowsing recentBrowsing = mock(RecentBrowsing.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        ModelUsageQueries queries = new ModelUsageQueries(mock(ModelUsagePort.class),
                mock(ModelUsagePort.DailyAnalytics.class), new PaginationLimits(100));
        mvc = MockMvcBuilders.standaloneSetup(new LearningController(visits, counts, statistics, recentCourses,
                        recentBrowsing, new PaginationLimits(150)),
                        new ModelUsageController(queries))
                .setControllerAdvice(new LearningErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(identity(AccessLevel.STUDENT)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(identity(AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("student", "student-csrf")).thenReturn(true);
    }

    @Test
    void sectionAndMaterialVisitCountsAreSessionReadsOfVisibleObjects() throws Exception {
        UUID sectionId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        var viewer = identity(AccessLevel.STUDENT);
        when(sessions.resolve("student")).thenReturn(Optional.of(viewer));
        var asOf = Instant.parse("2026-12-12T03:00:00Z");
        when(counts.sectionCount(sectionId)).thenReturn(new LearningViews.StudentVisitCount(0, asOf))
                .thenThrow(new LearningFailure(404, "SECTION_NOT_FOUND", "Section not found."));
        when(statistics.materialCount(viewer.accountId(), materialId))
                .thenReturn(new LearningViews.StudentVisitCount(2, asOf))
                .thenThrow(new LearningFailure(404, "MATERIAL_NOT_FOUND", "Material not found."));

        var section = "/api/v1/sections/{id}/visit-count";
        var material = "/api/v1/materials/{id}/visit-count";
        mvc.perform(get(section, sectionId)).andExpect(status().isUnauthorized());
        mvc.perform(get(material, materialId)).andExpect(status().isUnauthorized());
        mvc.perform(get(section, sectionId).cookie(session("student")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.objectType").value("section"))
                .andExpect(jsonPath("$.objectId").value(sectionId.toString()))
                .andExpect(jsonPath("$.studentVisits").value(0)).andExpect(jsonPath("$.asOf").value(asOf.toString()));
        mvc.perform(get(material, materialId).cookie(session("student")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.objectType").value("material"))
                .andExpect(jsonPath("$.objectId").value(materialId.toString()))
                .andExpect(jsonPath("$.studentVisits").value(2)).andExpect(jsonPath("$.asOf").value(asOf.toString()));
        mvc.perform(get(section, sectionId).cookie(session("student")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SECTION_NOT_FOUND"));
        mvc.perform(get(material, materialId).cookie(session("student")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MATERIAL_NOT_FOUND"));
        verifyNoInteractions(visits);
    }

    @Test
    void anonymousConfirmationIsRejected() throws Exception {
        mvc.perform(post("/api/v1/learning/visits").contentType(MediaType.APPLICATION_JSON)
                        .content(visitJson())).andExpect(status().isUnauthorized());
    }

    @Test
    void confirmationRequiresMatchingOriginAndCsrf() throws Exception {
        String url = ORIGIN + ":443/api/v1/learning/visits";
        mvc.perform(post(url).cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "wrong")
                        .contentType(MediaType.APPLICATION_JSON).content(visitJson()))
                .andExpect(status().isForbidden());

        mvc.perform(post(url).cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "student-csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(visitJson()))
                .andExpect(status().isNoContent());
        verify(visits).confirm(any(), any(), any());
    }

    @Test
    void statisticsRequireAdministrator() throws Exception {
        mvc.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("student"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/llm-calls").cookie(session("student"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/llm-calls/summary")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/llm-calls")
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void modelUsageEndpointsBindProviderModelAndFiltersConsistently() throws Exception {
        var from = Instant.parse("2026-12-01T00:00:00Z");
        var to = Instant.parse("2026-12-08T00:00:00Z");
        var expectedFilter = new ModelUsagePort.Filter(from, to, "ProviderA", "shared-model",
                ModelUsagePort.Purpose.SEARCH_QUERY, ModelUsagePort.Outcome.SUCCEEDED);
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 13L, 2L, 15L, 0, 0L, 0);
        var summary = new ModelUsagePort.Summary(Instant.parse("2026-12-08T00:00:00Z"), totals,
                java.util.List.of(new ModelUsagePort.ModelTotals("ProviderA", "shared-model", totals)));
        var bucket = new ModelUsagePort.DailyBucket(from, Instant.parse("2026-12-02T00:00:00Z"), totals);
        var attempt = new ModelUsagePort.Attempt(UUID.randomUUID(), "ProviderA", "shared-model",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.SEARCH_QUERY,
                Instant.parse("2026-12-07T00:00:00Z"), ModelUsagePort.Outcome.SUCCEEDED, 5L, 1, null,
                11L, 2L, 13L, "request-a", null, null, null, null, null);
        ModelUsagePort port = mock(ModelUsagePort.class);
        ModelUsagePort.DailyAnalytics analytics = mock(ModelUsagePort.DailyAnalytics.class);
        when(port.summarize(expectedFilter)).thenReturn(summary);
        when(analytics.summarizeWithDaily(expectedFilter))
                .thenReturn(new ModelUsagePort.SummaryWithDaily(summary, java.util.List.of(bucket)));
        when(port.read(expectedFilter, 2, 2)).thenReturn(new ModelUsagePort.AttemptPage(
                java.util.List.of(attempt), 1, false, Instant.parse("2026-12-08T00:00:00Z")));
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(
                        new ModelUsageQueries(port, analytics, new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", from.toString()).param("to", to.toString())
                        .param("provider", "ProviderA").param("model", "shared-model")
                        .param("purpose", "SEARCH_QUERY").param("outcome", "SUCCEEDED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.byModel[0].provider").value("ProviderA"))
                .andExpect(jsonPath("$.byModel[0].model").value("shared-model"));
        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", from.toString()).param("to", to.toString())
                        .param("provider", "ProviderA").param("model", "shared-model")
                        .param("purpose", "SEARCH_QUERY").param("outcome", "SUCCEEDED")
                        .param("includeDaily", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.daily[0].calls").value(1));
        custom.perform(get("/api/v1/admin/llm-calls").cookie(session("admin"))
                        .param("from", from.toString()).param("to", to.toString())
                        .param("provider", "ProviderA").param("model", "shared-model")
                        .param("purpose", "SEARCH_QUERY").param("outcome", "SUCCEEDED")
                        .param("page", "2").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].provider").value("ProviderA"))
                .andExpect(jsonPath("$.items[0].model").value("shared-model"))
                .andExpect(jsonPath("$.total").value(1));
        var modelOnlyFilter = new ModelUsagePort.Filter(from, to, null, "shared-model", null, null);
        when(port.summarize(modelOnlyFilter)).thenReturn(summary);
        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", from.toString()).param("to", to.toString())
                        .param("model", "shared-model"))
                .andExpect(status().isOk());

        verify(port).summarize(expectedFilter);
        verify(port).summarize(modelOnlyFilter);
        verify(analytics).summarizeWithDaily(expectedFilter);
        verify(port).read(expectedFilter, 2, 2);
    }

    @Test
    void modelUsageSummaryIsProjectedForAdministrators() throws Exception {
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0, 0L, 0);
        var summary = new ModelUsagePort.Summary(java.time.Instant.parse("2026-12-08T00:00:00Z"), totals,
                java.util.List.of(new ModelUsagePort.ModelTotals("dashscope", "qwen3.7-text-embedding-flash", totals)));
        ModelUsagePort port = mock(ModelUsagePort.class);
        when(port.summarize(any())).thenReturn(summary);
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(port, mock(ModelUsagePort.DailyAnalytics.class), new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.calls").value(1))
                .andExpect(jsonPath("$.tokensOut").value(0))
                .andExpect(jsonPath("$.byModel[0].model").value("qwen3.7-text-embedding-flash"));
    }

    @Test
    void modelUsageAttemptsArePagedForAdministrators() throws Exception {
        ModelUsagePort port = mock(ModelUsagePort.class);
        when(port.read(any(), any(Integer.class), any(Integer.class))).thenReturn(new ModelUsagePort.AttemptPage(
                java.util.List.of(), 0, false, java.time.Instant.now()));
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(port, mock(ModelUsagePort.DailyAnalytics.class),
                        new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z")
                        .param("page", "1").param("size", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items").isArray());
        custom.perform(get("/api/v1/admin/llm-calls").cookie(session("admin"))
                        .param("from", "2026-12-08T00:00:00Z").param("to", "2026-12-01T00:00:00Z"))
                .andExpect(status().isBadRequest());
        custom.perform(get("/api/v1/admin/llm-calls").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z")
                        .param("page", "502").param("size", "20"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void modelUsageSummaryIncludesDailyBucketsWhenRequested() throws Exception {
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, 0L, 27L, 0, 0L, 0);
        var summary = new ModelUsagePort.Summary(java.time.Instant.now(), totals, java.util.List.of());
        var bucket = new ModelUsagePort.DailyBucket(java.time.Instant.now(), java.time.Instant.now(), totals);
        var analytics = mock(ModelUsagePort.DailyAnalytics.class);
        when(analytics.summarizeWithDaily(any())).thenReturn(
                new ModelUsagePort.SummaryWithDaily(summary, java.util.List.of(bucket)));
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(mock(ModelUsagePort.class), analytics, new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z")
                        .param("includeDaily", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.daily[0].calls").value(1));
    }

    @Test
    void modelUsageDailySummaryRejectsWindowLongerThan31DaysBeforeQueryingProvider() throws Exception {
        var analytics = mock(ModelUsagePort.DailyAnalytics.class);
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(mock(ModelUsagePort.class), analytics, new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-11-01T00:00:00Z").param("to", "2026-12-02T00:00:00.001Z")
                        .param("includeDaily", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(analytics);
    }

    @Test
    void recentCoursesAndBrowsingAreSessionOnlyAndKeepTheirContracts() throws Exception {
        UUID course = UUID.fromString("00000000-0000-4000-8000-000000000101");
        Instant now = Instant.parse("2026-12-17T04:00:00Z");
        when(recentCourses.read(any())).thenReturn(new LearningViews.RecentCourses(List.of(
                new LearningViews.RecentCourse(course, "Data structures", "/api/v1/public/course-covers/" + course,
                        now, new LearningViews.RecentResumeSection(UUID.randomUUID(), "Section", now),
                        List.of(UUID.randomUUID()),
                        new LearningViews.RecentPractice(UUID.randomUUID(), null, "课程作业", now)))));
        when(recentBrowsing.read(any(), any(Integer.class), any())).thenReturn(new LearningViews.RecentBrowsing(
                now, List.of(new LearningViews.BrowseDay(LocalDate.parse("2026-12-17"),
                        LearningViews.BrowsePeriod.TODAY,
                        List.of(new LearningViews.BrowseCourseItem(course, "Data structures", null, now, null,
                                new LearningViews.BrowseMaterialVisit(UUID.randomUUID(), "Material", now),
                                new LearningViews.RecentPractice(UUID.randomUUID(), null, "课程作业", now))))),
                "next-cursor"));

        mvc.perform(get("/api/v1/me/recent-courses")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me/recent-browsing")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/me/recent-courses").cookie(session("student")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].courseId").value(course.toString()))
                .andExpect(jsonPath("$.items[0].title").value("Data structures"))
                .andExpect(jsonPath("$.items[0].resumeSection.title").value("Section"));
        mvc.perform(get("/api/v1/me/recent-browsing").cookie(session("student"))
                        .param("limit", "5").param("cursor", "abc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.asOf").value("2026-12-17T04:00:00Z"))
                .andExpect(jsonPath("$.items[0].date").value("2026-12-17"))
                .andExpect(jsonPath("$.items[0].period").value("TODAY"))
                .andExpect(jsonPath("$.items[0].items[0].itemType").value("COURSE"))
                .andExpect(jsonPath("$.nextCursor").value("next-cursor"));
        verify(recentBrowsing).read(any(), any(Integer.class), any());
    }

    @Test
    void recentBrowsingValidatesLimitAndOldRecordsRouteIsGone() throws Exception {
        when(recentBrowsing.read(any(), any(Integer.class), any())).thenReturn(new LearningViews.RecentBrowsing(
                Instant.parse("2026-12-17T04:00:00Z"), List.of(), null));
        mvc.perform(get("/api/v1/me/recent-browsing").cookie(session("student")).param("limit", "101"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        verify(recentBrowsing).read(any(), org.mockito.ArgumentMatchers.eq(101), any());
        mvc.perform(get("/api/v1/me/recent-browsing").cookie(session("student")).param("limit", "151"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/me/learning-records").cookie(session("student")))
                .andExpect(status().isNotFound());
    }

    private static String visitJson() {
        return "{\"visitId\":\"" + UUID.randomUUID() + "\",\"courseId\":\"" + UUID.randomUUID()
                + "\",\"contentId\":\"" + UUID.randomUUID() + "\"}";
    }

    private static SessionAccess.Identity identity(AccessLevel level) {
        return new SessionAccess.Identity(UUID.randomUUID(), level);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }


}
