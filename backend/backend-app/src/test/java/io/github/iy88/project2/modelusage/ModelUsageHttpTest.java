package io.github.iy88.project2.modelusage;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitWebConfig(ModelUsageHttpTest.Web.class)
@TestPropertySource(properties = "PAGINATION_MAX_ITEMS=100")
class ModelUsageHttpTest {
    @EnableWebMvc
    @ComponentScan(basePackageClasses = {ModelUsageController.class, ApiSecurity.class})
    static class Web { }

    private static final Instant FROM = Instant.parse("2026-12-01T16:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-03T16:00:00Z");
    private static final ModelUsagePort.Filter FILTER = new ModelUsagePort.Filter(FROM, TO, "provider-a",
            "shared-model", ModelUsagePort.Purpose.QA_GENERATION, null);

    @MockitoBean
    private SessionAccess sessions;
    @MockitoBean
    private ModelUsagePort usage;
    @MockitoBean
    private ModelUsagePort.DailyAnalytics daily;
    private MockMvc mvc;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context) {
        when(sessions.resolve("admin")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN)));
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean(RequestCorrelation.class)).build();
    }

    @Test
    void summaryAndDailyUseTheSameQaFilterAndEachBucketsOwnDispatchAndCacheTotals() throws Exception {
        var totals = new ModelUsagePort.UsageTotals(0, 2, 1, 0, 1, 0, 12L, 3L, 15L, 1, 5L, 1);
        var first = new ModelUsagePort.UsageTotals(0, 1, 1, 0, 0, 0, 12L, 3L, 15L, 0, 5L, 0);
        var second = new ModelUsagePort.UsageTotals(0, 1, 0, 0, 1, 0, 0L, 0L, 0L, 1, 0L, 1);
        var summary = new ModelUsagePort.Summary(TO, totals,
                List.of(new ModelUsagePort.ModelTotals("provider-a", "shared-model", totals)));
        Instant midnight = FROM.plusSeconds(86_400);
        when(usage.summarize(FILTER)).thenReturn(summary);
        when(daily.summarizeWithDaily(FILTER)).thenReturn(new ModelUsagePort.SummaryWithDaily(summary, List.of(
                new ModelUsagePort.DailyBucket(FROM, midnight, first),
                new ModelUsagePort.DailyBucket(midnight, TO, second))));

        mvc.perform(request("/summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.calls").value(2))
                .andExpect(jsonPath("$.authorizedUnsentCount").value(1))
                .andExpect(jsonPath("$.cacheHitInputTokens").value(5))
                .andExpect(jsonPath("$.byModel[0].provider").value("provider-a"))
                .andExpect(jsonPath("$.byModel[0].model").value("shared-model"))
                .andExpect(jsonPath("$.byModel[0].authorizedUnsentCount").value(1))
                .andExpect(jsonPath("$.byModel[0].cacheHitInputTokens").value(5))
                .andExpect(jsonPath("$.daily").doesNotExist());
        mvc.perform(request("/summary").param("includeDaily", "true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.calls").value(2))
                .andExpect(jsonPath("$.daily[0].cacheHitInputTokens").value(5))
                .andExpect(jsonPath("$.daily[0].authorizedUnsentCount").value(0))
                .andExpect(jsonPath("$.daily[1].cacheHitInputTokens").value(0))
                .andExpect(jsonPath("$.daily[1].authorizedUnsentCount").value(1));
        verify(usage).summarize(FILTER);
        verify(daily).summarizeWithDaily(FILTER);
    }

    @Test
    void identicalOutcomesKeepDistinctSendEvidenceAndReportedZeroVersusAbsentCache() throws Exception {
        var sent = attempt(FROM.plusSeconds(2), 0L);
        var unconfirmed = attempt(null, null);
        when(usage.read(FILTER, 2, 2)).thenReturn(new ModelUsagePort.AttemptPage(
                List.of(sent, unconfirmed), 4, false, TO));

        mvc.perform(request("").param("page", "2").param("size", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items[0].purpose").value("QA_GENERATION"))
                .andExpect(jsonPath("$.items[0].sentAt").exists())
                .andExpect(jsonPath("$.items[0].endedAt").exists())
                .andExpect(jsonPath("$.items[0].cacheHitInputTokens").value(0))
                .andExpect(jsonPath("$.items[1].sentAt").hasJsonPath())
                .andExpect(jsonPath("$.items[1].sentAt").isEmpty())
                .andExpect(jsonPath("$.items[1].cacheHitInputTokens").hasJsonPath())
                .andExpect(jsonPath("$.items[1].cacheHitInputTokens").isEmpty());
        verify(usage).read(FILTER, 2, 2);
    }

    private static ModelUsagePort.Attempt attempt(Instant sentAt, Long cache) {
        return new ModelUsagePort.Attempt(UUID.randomUUID(), FILTER.provider(), FILTER.model(),
                ModelUsagePort.Operation.GENERATION, FILTER.purpose(), FROM, ModelUsagePort.Outcome.UNKNOWN,
                null, 1, null, null, null, null, null, null, null, cache, sentAt, FROM.plusSeconds(10));
    }

    private static MockHttpServletRequestBuilder request(String suffix) {
        return get("/api/v1/admin/llm-calls" + suffix).cookie(new Cookie(SessionAccess.SESSION_COOKIE, "admin"))
                .param("from", FROM.toString()).param("to", TO.toString()).param("provider", "provider-a")
                .param("model", "shared-model").param("purpose", "QA_GENERATION");
    }
}
