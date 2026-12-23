package io.github.iy88.project2.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;
import tools.jackson.databind.json.JsonMapper;

class ApiContractTest {
    private static final String ORIGIN = "https://admin.example.test";
    private static final String EXAMPLES = ORIGIN + ":443/api/v1/skeleton/examples";

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ExampleController(new PaginationLimits(100)))
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(sessions))
                .addFilters(new RequestCorrelation())
                .build();
        when(sessions.resolve("student")).thenReturn(Optional.of(identity(AccessLevel.STUDENT)));
        when(sessions.resolve("pending")).thenReturn(Optional.of(identity(AccessLevel.PENDING_TEACHER)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(identity(AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("admin", "admin-csrf")).thenReturn(true);
        when(sessions.matchesEntryCsrf("entry", "entry-csrf")).thenReturn(true);
    }

    @Test
    void asyncDisconnectDoesNotAppendJsonToCommittedEventStream() throws Exception {
        var response = new MockHttpServletResponse();
        response.setContentType("text/event-stream");
        response.flushBuffer();
        var request = new MockHttpServletRequest();
        request.setAttribute(RequestCorrelation.ATTRIBUTE, "test-trace");
        var web = new ServletWebRequest(request, response);
        var advice = new ApiErrorAdvice();
        assertThat(advice.internalError(new IllegalStateException("stream closed"), web)).isNull();
        assertThat(advice.apiFailure(new ApiFailure(HttpStatus.UNAUTHORIZED, "EXPIRED", "Expired"), web))
                .isNull();
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    void servesDocumentedPaginationAndCorrespondingCorrelationId() throws Exception {
        var result = mvc.perform(get(EXAMPLES).cookie(session("student")).header("X-Request-Id", "caller-value"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items[0].name").value("Example"))
                .andExpect(jsonPath("$.total").value(1))
                .andReturn().getResponse();
        mvc.perform(get(EXAMPLES).cookie(session("pending"))).andExpect(status().isOk());
        assertThat(UUID.fromString(result.getHeader("X-Request-Id"))).isNotNull();
        var actual = mapper.readTree(result.getContentAsByteArray());
        try (var openApi = getClass().getResourceAsStream("/contracts/examples.openapi.json")) {
            var spec = mapper.readTree(openApi);
            assertThat(spec.at("/paths/~1skeleton~1examples/get/responses/200").isMissingNode()).isFalse();
            assertThat(actual.propertyNames()).containsExactlyInAnyOrderElementsOf(
                    spec.at("/components/schemas/ExamplePage/properties").propertyNames());
            assertThat(actual.at("/items/0").propertyNames()).containsExactlyInAnyOrderElementsOf(
                    spec.at("/components/schemas/Example/properties").propertyNames());
        }
        assertThat(PageRequest.parse(2, 5, "name,desc", Set.of("id", "name"), "id", new PaginationLimits(100)).order())
                .containsExactly(new PageRequest.Sort("name", PageRequest.Direction.DESC),
                        new PageRequest.Sort("id", PageRequest.Direction.ASC));
        mvc.perform(get(EXAMPLES).cookie(session("student")).param("size", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(EXAMPLES).cookie(session("student")).param("page", "invalid"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void distinguishesAnonymousInsufficientPermissionAndMissingCsrf() throws Exception {
        var rejected = mvc.perform(get(EXAMPLES))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andReturn().getResponse();
        assertThat(mapper.readTree(rejected.getContentAsByteArray()).get("traceId").asText())
                .isEqualTo(rejected.getHeader("X-Request-Id"));

        mvc.perform(post(EXAMPLES).cookie(session("student")).header("Origin", ORIGIN))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post(EXAMPLES).cookie(session("admin")).header("Origin", ORIGIN))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(EXAMPLES).cookie(session("admin")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "admin-csrf", "duplicate"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(EXAMPLES).cookie(session("admin")).header("Origin", "https://user.example.test")
                        .header("X-CSRF-Token", "admin-csrf"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(EXAMPLES).cookie(session("admin")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "admin-csrf"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(1));
    }

    @Test
    void checksEntryAndOriginOnlyWritesAndFailsClosedDuringOutage() throws Exception {
        String url = ORIGIN + ":443/api/v1/skeleton/entry";
        mvc.perform(post(url).header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf"))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).header("Origin", ORIGIN).header("X-CSRF-Token", "entry-csrf")
                        .cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry")))
                .andExpect(status().isOk());
        String originOnly = ORIGIN + ":443/api/v1/skeleton/origin-only";
        mvc.perform(post(originOnly).header("Origin", ORIGIN)).andExpect(status().isOk());
        mvc.perform(post(originOnly)).andExpect(status().isForbidden());
        when(sessions.resolve("outage")).thenThrow(new SessionAccess.Unavailable(null));
        mvc.perform(get(EXAMPLES).cookie(session("outage")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_UNAVAILABLE"));
    }

    @Test
    void appliesConfiguredMaximumToPageSizeAndCursorLimit() {
        var limits = new PaginationLimits(5);
        assertThat(limits.resolve(null)).isEqualTo(5);
        assertThat(limits.resolve(4)).isEqualTo(4);
        assertThat(PageRequest.parse(2, 5, null, Set.of("id"), "id", limits).offset()).isEqualTo(5);
        assertThatThrownBy(() -> limits.resolve(6)).isInstanceOf(ApiFailure.class);
        assertThatThrownBy(() -> new PaginationLimits(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void productionWiringRequiresSessionAccess() {
        new ApplicationContextRunner().withUserConfiguration(ApiSecurity.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("SessionAccess");
        });
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }

    private static SessionAccess.Identity identity(AccessLevel level) {
        return new SessionAccess.Identity(UUID.randomUUID(), level);
    }

    @RestController
    @Profile("sk05-contract-test")
    static class ExampleController {
        private final PaginationLimits paginationLimits;

        ExampleController(PaginationLimits paginationLimits) {
            this.paginationLimits = paginationLimits;
        }

        @GetMapping("/api/v1/skeleton/examples")
        @ApiAccess(minimum = AccessLevel.STUDENT)
        Page<Example> list(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
                @RequestParam(required = false) String sort) {
            return PageRequest.parse(page, size, sort, Set.of("id", "name"), "id", paginationLimits)
                    .result(List.of(new Example(1, "Example")), 1);
        }

        @PostMapping("/api/v1/skeleton/examples")
        @ApiAccess(minimum = AccessLevel.ADMIN)
        Example write() {
            return new Example(1, "Example");
        }

        @PostMapping("/api/v1/skeleton/entry")
        @ApiAccess(ApiAccess.Mode.ENTRY)
        void entry() { }

        @PostMapping("/api/v1/skeleton/origin-only")
        @ApiAccess(ApiAccess.Mode.ORIGIN_ONLY)
        void originOnly() { }
    }

    record Example(int id, String name) { }
}
