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
import io.github.iy88.project2.statistics.LearningVisits;
import io.github.iy88.project2.statistics.PersonalLearningRecords;

import jakarta.servlet.http.Cookie;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LearningHttpTest {
    private static final String ORIGIN = "https://admin.example.test";

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final LearningVisits visits = mock(LearningVisits.class);
    private final CourseStudentCounts counts = mock(CourseStudentCounts.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        ModelUsageQueries queries = new ModelUsageQueries(provider(null), provider((ModelUsagePort.DailyAnalytics) null), new PaginationLimits(100));
        mvc = MockMvcBuilders.standaloneSetup(new LearningController(visits, counts, mock(PersonalLearningRecords.class)),
                        new ModelUsageController(queries))
                .setControllerAdvice(new LearningErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(identity(AccessLevel.STUDENT)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(identity(AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("student", "student-csrf")).thenReturn(true);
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
    }

    @Test
    void missingModelUsageDependencyIsUnavailable() throws Exception {
        mvc.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MODEL_USAGE_UNAVAILABLE"));
    }

    @Test
    void modelUsageSummaryIsProjectedForAdministrators() throws Exception {
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, null, 27L, 0);
        var summary = new ModelUsagePort.Summary(java.time.Instant.parse("2026-12-08T00:00:00Z"), totals,
                java.util.List.of(new ModelUsagePort.ModelTotals("dashscope", "qwen3.7-text-embedding-flash", totals)));
        ModelUsagePort port = mock(ModelUsagePort.class);
        when(port.summarize(any())).thenReturn(summary);
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(provider(port), provider((ModelUsagePort.DailyAnalytics) null), new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-12-01T00:00:00Z").param("to", "2026-12-08T00:00:00Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.calls").value(1))
                .andExpect(jsonPath("$.tokensOut").isEmpty())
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
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(provider(port), provider((ModelUsagePort.DailyAnalytics) null),
                        new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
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
        var totals = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 27L, null, 27L, 0);
        var summary = new ModelUsagePort.Summary(java.time.Instant.now(), totals, java.util.List.of());
        var bucket = new ModelUsagePort.DailyBucket(java.time.Instant.now(), java.time.Instant.now(), totals);
        var analytics = mock(ModelUsagePort.DailyAnalytics.class);
        when(analytics.summarizeWithDaily(any())).thenReturn(
                new ModelUsagePort.SummaryWithDaily(summary, java.util.List.of(bucket)));
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var custom = MockMvcBuilders
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(provider((ModelUsagePort) null),
                        provider(analytics), new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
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
                .standaloneSetup(new ModelUsageController(new ModelUsageQueries(provider((ModelUsagePort) null),
                        provider(analytics), new PaginationLimits(100))))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();

        custom.perform(get("/api/v1/admin/llm-calls/summary").cookie(session("admin"))
                        .param("from", "2026-11-01T00:00:00Z").param("to", "2026-12-02T00:00:00.001Z")
                        .param("includeDaily", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(analytics);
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

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T port) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(port);
        return provider;
    }
}
