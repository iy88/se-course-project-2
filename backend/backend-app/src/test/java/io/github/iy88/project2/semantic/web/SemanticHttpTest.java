package io.github.iy88.project2.semantic.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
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
import io.github.iy88.project2.semantic.RecommendationReadPort;
import io.github.iy88.project2.semantic.SemanticNetworkReadPort;
import io.github.iy88.project2.semantic.SemanticViews;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SemanticHttpTest {
    private static final String NETWORK = "/api/v1/semantic-network";
    private static final String ME = "/api/v1/me/recommendations";
    private final UUID account = UUID.randomUUID();
    private final UUID course = UUID.randomUUID();
    private final String sections = "/api/v1/courses/" + course + "/semantic-network";
    private final RecommendationReadPort personal = mock(RecommendationReadPort.class);
    private final SemanticNetworkReadPort network = mock(SemanticNetworkReadPort.class);
    private final Cookie cookie = new Cookie(SessionAccess.SESSION_COOKIE, "student");
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var sessions = mock(SessionAccess.class);
        when(sessions.resolve("student")).thenReturn(Optional.of(new SessionAccess.Identity(account, AccessLevel.STUDENT)));
        mvc = MockMvcBuilders.standaloneSetup(new SemanticController(personal, network, new PaginationLimits(100)))
                .addFilters(new RequestCorrelation()).addInterceptors(new ApiSecurity(sessions))
                .setControllerAdvice(new ApiErrorAdvice()).build();
    }

    @Test
    void rejectsAnonymousAndInvalidInputsBeforeQueryingProjections() throws Exception {
        for (String path : List.of(ME, NETWORK, sections, NETWORK + "/nodes?q=math")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        for (String path : List.of(ME + "?limit=21", NETWORK + "?limit=101", sections + "?limit=0",
                NETWORK + "?mode=RAW", NETWORK + "/nodes?q=", NETWORK + "/nodes?q=test&limit=51")) {
            mvc.perform(get(path).cookie(cookie)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(personal, network);
    }

    @Test
    void sessionScopesReadOnlyResponsesAndUnavailableStates() throws Exception {
        when(personal.read(account, 4)).thenReturn(new SemanticViews.Recommendations(
                SemanticViews.Availability.EMPTY, null, List.of()));
        mvc.perform(get(ME).cookie(cookie).param("accountId", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recommendationAvailability").value("EMPTY"));
        when(network.graph(eq(account), any(), any(), any(), eq(60))).thenReturn(new SemanticViews.Graph(
                SemanticViews.Availability.UPDATING, null, null, List.of(), List.of(), null, .65));
        for (String path : List.of(NETWORK, sections)) {
            mvc.perform(get(path).cookie(cookie)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.networkAvailability").value("UPDATING"));
        }
        when(network.search(account, "math", null, null, 20)).thenReturn(new SemanticViews.NodePage(List.of(), null));
        mvc.perform(get(NETWORK + "/nodes?q=math").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void courseAndSectionNetworksExposeTheVisibleCategory() throws Exception {
        var category = new SemanticViews.Category(UUID.randomUUID(), "数据库系统");
        var node = new SemanticViews.Node("COURSE:" + course, "COURSE", course, null, null,
                UUID.randomUUID(), "事务", "事务", null, category);
        when(network.graph(eq(account), any(), any(), any(), eq(60))).thenReturn(new SemanticViews.Graph(
                SemanticViews.Availability.READY, UUID.randomUUID(), null, List.of(node), List.of(), null, .65));
        for (String path : List.of(NETWORK, sections)) {
            mvc.perform(get(path).cookie(cookie)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.nodes[0].category.categoryId").value(category.categoryId().toString()))
                    .andExpect(jsonPath("$.nodes[0].category.name").value("数据库系统"));
        }
    }

    @Test
    void reportsFailedFirstBuildOnBothGraphRoutes() throws Exception {
        when(network.graph(eq(account), any(), any(), any(), anyInt())).thenThrow(new SemanticViews.Unavailable());
        for (String path : List.of(NETWORK, sections)) {
            mvc.perform(get(path).cookie(cookie)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SEMANTIC_NETWORK_UNAVAILABLE"));
        }
    }

    @Test
    void mapsReadPolicyErrorsWithoutExposingHiddenObjects() throws Exception {
        when(network.graph(eq(account), any(), any(), any(), anyInt())).thenThrow(new SemanticViews.Changed(),
                new SemanticViews.Missing(), new SemanticViews.Invalid(), new SemanticViews.Forbidden());
        mvc.perform(get(NETWORK).cookie(cookie)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SEMANTIC_PROJECTION_CHANGED"));
        mvc.perform(get(sections).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get(NETWORK).cookie(cookie)).andExpect(status().isBadRequest());
        mvc.perform(get(NETWORK).cookie(cookie)).andExpect(status().isForbidden());
    }
}
