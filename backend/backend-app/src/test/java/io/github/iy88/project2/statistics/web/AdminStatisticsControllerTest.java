package io.github.iy88.project2.statistics.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.feedback.FeedbackStatistics;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.statistics.LearningFailure;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.LearningViews;
import io.github.iy88.project2.statistics.StatisticsOverview;

import jakarta.servlet.http.Cookie;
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
    private final LearningStatistics learning = mock(LearningStatistics.class);
    private final FeedbackStatistics feedback = mock(FeedbackStatistics.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new AdminStatisticsController(overview, learning, feedback))
                .setControllerAdvice(new LearningErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("admin")).thenReturn(Optional.of(identity(AccessLevel.ADMIN)));
        when(sessions.resolve("student")).thenReturn(Optional.of(identity(AccessLevel.STUDENT)));
    }

    @Test
    void projectsLearningOverviewWithDailyBuckets() throws Exception {
        Instant asOf = Instant.parse("2026-12-12T02:00:00Z");
        when(overview.read(any())).thenReturn(new LearningViews.LearningOverview(12, 30, 40, 50, 9,
                asOf.minusSeconds(604_800), asOf, asOf, List.of(
                        new LearningViews.DailyLearning(asOf.minusSeconds(86_400), asOf, 3, 4, 5, 6, 2))));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")).param("period", "7d"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeStudents").value(12))
                .andExpect(jsonPath("$.questionCount").value(9))
                .andExpect(jsonPath("$.daily[0].questionCount").value(2))
                .andExpect(jsonPath("$.newQuestionCount").doesNotExist())
                .andExpect(jsonPath("$.content").doesNotExist())
                .andExpect(jsonPath("$.materialVisits").value(50))
                .andExpect(jsonPath("$.daily[0].bucketFrom").exists())
                .andExpect(jsonPath("$.daily[0].materialVisits").value(6))
                .andExpect(jsonPath("$.asOf").exists());
    }

    @Test
    void projectsFeedbackMetricsWithDailyBuckets() throws Exception {
        Instant asOf = Instant.parse("2026-12-12T02:00:00Z");
        when(feedback.read(any(), any())).thenReturn(new FeedbackStatistics.View(
                new FeedbackMetrics.Snapshot(5, 1, 2, 2, 120L, 3, 1), asOf.minusSeconds(604_800), asOf, asOf,
                List.of(new FeedbackStatistics.Daily(asOf.minusSeconds(86_400), asOf, 2, 1))));

        mvc.perform(get("/api/v1/admin/statistics/feedback").cookie(session("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inProgress").value(2))
                .andExpect(jsonPath("$.avgReplySeconds").value(120))
                .andExpect(jsonPath("$.daily[0].submitted").value(2))
                .andExpect(jsonPath("$.daily[0].replied").value(1));
    }

    @Test
    void projectsOneObjectReach() throws Exception {
        UUID course = UUID.randomUUID();
        Instant asOf = Instant.parse("2026-12-12T02:00:00Z");
        when(learning.object(any(), any(), any(), any())).thenReturn(new LearningViews.ObjectStatistics("course",
                course, 4, 9, asOf.minusSeconds(604_800), asOf, asOf,
                List.of(new LearningViews.DailyObjectVisits(asOf.minusSeconds(86_400), asOf, 3))));

        mvc.perform(get("/api/v1/admin/statistics/objects").cookie(session("admin"))
                        .param("objectType", "course").param("objectId", course.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.objectType").value("course"))
                .andExpect(jsonPath("$.studentsTotal").value(4))
                .andExpect(jsonPath("$.daily[0].visits").value(3));
    }

    @Test
    void nonAdministratorsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/admin/statistics").cookie(session("student")))
                .andExpect(status().isForbidden());
    }

    @Test
    void dependencyFailureIsReportedAsUnavailable() throws Exception {
        when(overview.read(any())).thenThrow(
                new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Statistics are temporarily unavailable."));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STATISTICS_UNAVAILABLE"));
    }

    @Test
    void invalidPeriodIsRejected() throws Exception {
        when(overview.read(any())).thenThrow(
                new LearningFailure(400, "INVALID_REQUEST", "Invalid period."));

        mvc.perform(get("/api/v1/admin/statistics").cookie(session("admin")).param("period", "1y"))
                .andExpect(status().isBadRequest());
    }

    private static SessionAccess.Identity identity(AccessLevel level) {
        return new SessionAccess.Identity(UUID.randomUUID(), level);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
