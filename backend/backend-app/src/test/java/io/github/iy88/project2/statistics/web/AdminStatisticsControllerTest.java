package io.github.iy88.project2.statistics.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.statistics.LearningFailure;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.StatisticsOverview;

import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminStatisticsControllerTest {
    private final SessionAccess sessions = mock(SessionAccess.class);
    private final StatisticsOverview overview = mock(StatisticsOverview.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new AdminStatisticsController(overview))
                .setControllerAdvice(new LearningErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("admin")).thenReturn(Optional.of(new SessionAccess.Identity(UUID.randomUUID(),
                AccessLevel.ADMIN)));
        when(sessions.resolve("student")).thenReturn(Optional.of(new SessionAccess.Identity(UUID.randomUUID(),
                AccessLevel.STUDENT)));
    }

    @Test
    void projectsEveryAggregateSection() throws Exception {
        Instant asOf = Instant.parse("2026-12-12T02:00:00Z");
        var totals = new ModelUsagePort.UsageTotals(1, 2, 2, 0, 0, 0, 27L, null, 27L, 0);
        var aggregates = new LearningViews.LearningAggregates(asOf,
                new LearningViews.ObjectAggregate("course", UUID.randomUUID(), 4, 9), 12, 30, 40, 50);
        var feedback = new FeedbackMetrics.Snapshot(5, 1, 2, 2, 120L, 3, 1);
        var summary = new ModelUsagePort.Summary(asOf, totals, List.of(
                new ModelUsagePort.ModelTotals("dashscope", "qwen3.7-text-embedding-flash", totals)));
        when(overview.read(any(), any(), any())).thenReturn(new StatisticsOverview.View(Duration.ofDays(7),
                aggregates, feedback, summary, asOf));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")).param("period", "7d"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object.objectType").value("course"))
                .andExpect(jsonPath("$.object.studentsTotal").value(4))
                .andExpect(jsonPath("$.feedback.inProgress").value(2))
                .andExpect(jsonPath("$.learning.activeStudents").value(12))
                .andExpect(jsonPath("$.learning.questions").value(0))
                .andExpect(jsonPath("$.llm.calls").value(2))
                .andExpect(jsonPath("$.llm.tokensOut").isEmpty())
                .andExpect(jsonPath("$.asOf").exists());
    }

    @Test
    void nonAdministratorsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/admin/statistics").cookie(session("student")))
                .andExpect(status().isForbidden());
    }

    @Test
    void dependencyFailureIsReportedAsUnavailable() throws Exception {
        when(overview.read(any(), any(), any())).thenThrow(
                new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Statistics are temporarily unavailable."));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STATISTICS_UNAVAILABLE"));
    }

    @Test
    void invalidPeriodIsRejected() throws Exception {
        when(overview.read(any(), any(), any())).thenThrow(
                new LearningFailure(400, "INVALID_REQUEST", "Invalid period."));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")).param("period", "1y"))
                .andExpect(status().isBadRequest());
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
