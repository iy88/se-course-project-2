package io.github.iy88.project2.account.quota;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;
import io.github.iy88.project2.account.support.AccountLifecycleErrorAdvice;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.model.AdminUsageReader;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AccountQuotaControllerTest {
    private static final String API = "https://accounts.example.test:443/api/v1";
    private static final String URL = API + "/account/llm-quota";
    private static final UUID STUDENT = UUID.fromString("00000000-0000-4000-8000-000000000201");
    private static final UUID TEACHER = UUID.fromString("00000000-0000-4000-8000-000000000202");
    private static final UUID PENDING = UUID.fromString("00000000-0000-4000-8000-000000000203");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000204");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000205");
    private static final Instant START = Instant.parse("2026-12-11T01:00:00Z");
    private static final Instant END = Instant.parse("2026-12-18T01:00:00Z");

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final OwnAccountQuota quota = mock(OwnAccountQuota.class);
    private final AdminUsageReader usage = mock(AdminUsageReader.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AccountQuotaController(quota, usage))
                .addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(sessions))
                .setControllerAdvice(new AccountLifecycleErrorAdvice(), new ApiErrorAdvice())
                .build();
        when(sessions.resolve("student"))
                .thenReturn(Optional.of(new SessionAccess.Identity(STUDENT, AccessLevel.STUDENT)));
        when(sessions.resolve("teacher"))
                .thenReturn(Optional.of(new SessionAccess.Identity(TEACHER, AccessLevel.TEACHER)));
        when(sessions.resolve("pending"))
                .thenReturn(Optional.of(new SessionAccess.Identity(PENDING, AccessLevel.PENDING_TEACHER)));
        when(sessions.resolve("admin"))
                .thenReturn(Optional.of(new SessionAccess.Identity(ADMIN, AccessLevel.ADMIN)));
    }

    @Test
    void returnsOnlyTheSessionAccountsQuotaWithNoStore() throws Exception {
        when(quota.get(STUDENT)).thenReturn(view(STUDENT, START, END,
                QuotaWindowState.ACTIVE, QuotaWindowState.EXHAUSTED));
        when(quota.get(TEACHER)).thenReturn(view(TEACHER, null, null,
                QuotaWindowState.UNSTARTED, QuotaWindowState.UNSTARTED));
        when(quota.get(PENDING)).thenReturn(view(PENDING, null, null,
                QuotaWindowState.UNSTARTED, QuotaWindowState.UNSTARTED));

        mvc.perform(get(URL).cookie(session("student")).param("accountId", OTHER.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().exists(RequestCorrelation.HEADER))
                .andExpect(jsonPath("$.accountId").value(STUDENT.toString()))
                .andExpect(jsonPath("$.quotaMode").value("STUDENT_OR_TEACHER"))
                .andExpect(jsonPath("$.costUnit").value("CREDIT"))
                .andExpect(jsonPath("$.sevenDay.reservedCost").doesNotExist())
                .andExpect(jsonPath("$.fiveHour.reservedCost").doesNotExist())
                .andExpect(jsonPath("$.sevenDay.quotaWindowState").value("ACTIVE"))
                .andExpect(jsonPath("$.sevenDay.windowStartedAt").value(START.toString()))
                .andExpect(jsonPath("$.sevenDay.windowEndsAt").value(END.toString()))
                .andExpect(jsonPath("$.fiveHour.quotaWindowState").value("EXHAUSTED"));
        verify(quota).get(STUDENT);
        verify(quota, never()).get(OTHER);

        mvc.perform(get(URL).cookie(session("teacher")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(TEACHER.toString()))
                .andExpect(jsonPath("$.sevenDay.quotaWindowState").value("UNSTARTED"))
                .andExpect(jsonPath("$.sevenDay.windowStartedAt").value(nullValue()))
                .andExpect(jsonPath("$.sevenDay.windowEndsAt").value(nullValue()))
                .andExpect(jsonPath("$.fiveHour.quotaWindowState").value("UNSTARTED"));
        verify(quota).get(TEACHER);

        mvc.perform(get(URL).cookie(session("pending")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(PENDING.toString()));
        verify(quota).get(PENDING);
        verify(usage, never()).read(any());
    }

    @Test
    void administratorSeesOnlyPersonalUsageAndNeverOpensQuotaWindows() throws Exception {
        when(usage.read(ADMIN)).thenReturn(new AdminUsageReader.Usage(END,
                new AdminUsageReader.Window(BigDecimal.ZERO, 0, 0),
                new AdminUsageReader.Window(new BigDecimal("3.25"), 4, 1)));
        mvc.perform(get(URL).cookie(session("admin")).param("accountId", OTHER.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.accountId").value(ADMIN.toString()))
                .andExpect(jsonPath("$.quotaMode").value("ADMIN_EXEMPT"))
                .andExpect(jsonPath("$.costUnit").value("CREDIT"))
                .andExpect(jsonPath("$.observedAt").value(END.toString()))
                .andExpect(jsonPath("$.fiveHour.knownCost").value(0))
                .andExpect(jsonPath("$.sevenDay.knownCost").value(3.25))
                .andExpect(jsonPath("$.sevenDay.callCount").value(4))
                .andExpect(jsonPath("$.sevenDay.missingCostCount").value(1))
                .andExpect(jsonPath("$.sevenDay.limit").doesNotExist())
                .andExpect(jsonPath("$.sevenDay.windowEndsAt").doesNotExist());
        verify(usage).read(ADMIN);
        verify(usage, never()).read(OTHER);
        verify(quota, never()).get(any());
    }

    @Test
    void anonymousRequestCannotReadUsage() throws Exception {
        mvc.perform(get(URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        verify(quota, never()).get(any());
        verify(usage, never()).read(any());
    }

    @Test
    void mapsAccountAndDatabaseFailuresToPublishedErrors() throws Exception {
        when(usage.read(ADMIN)).thenThrow(new DataAccessResourceFailureException("synthetic database outage"));
        mvc.perform(get(URL).cookie(session("admin")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"));

        when(quota.get(STUDENT)).thenThrow(new AccountLifecycleFailure(403, "FORBIDDEN", "Permission denied."));
        mvc.perform(get(URL).cookie(session("student")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        when(quota.get(TEACHER)).thenThrow(new DataAccessResourceFailureException("synthetic database outage"));
        mvc.perform(get(URL).cookie(session("teacher")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"));
    }

    private static SelfView view(UUID accountId, Instant start, Instant end, QuotaWindowState weeklyState,
            QuotaWindowState fiveState) {
        boolean unstarted = start == null;
        BigDecimal weeklySettled = unstarted ? BigDecimal.ZERO : new BigDecimal("3.000000");
        BigDecimal weeklyRemaining = unstarted ? new BigDecimal("10.000000") : new BigDecimal("6.000000");
        Window weekly = new Window(new BigDecimal("10.000000"), weeklySettled,
                weeklyRemaining, start, end, weeklyState);
        Window five = new Window(new BigDecimal("5.000000"),
                unstarted ? BigDecimal.ZERO : new BigDecimal("5.000000"),
                unstarted ? new BigDecimal("5.000000") : BigDecimal.ZERO, start, end, fiveState);
        return new SelfView(accountId, "STUDENT_OR_TEACHER", "CREDIT", weekly, five);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
