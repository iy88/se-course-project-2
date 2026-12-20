package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class NonApiAccessFilterTest {

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/courses", "/openapi.json", "/static/openapi.json", "/", "/assets/app.js",
        "/actuator/env", "/actuator"})
    void nonApiRoleBlocksBusinessAndStaticPaths(String path) throws Exception {
        verifyNotFound(AppRole.WORKER, "GET", path);
        verifyNotFound(AppRole.SCHEDULER, "GET", path);
    }

    @ParameterizedTest
    @EnumSource(value = AppRole.class, names = {"WORKER", "SCHEDULER"})
    void nonApiRoleAllowsOnlyHealthProbes(AppRole role) throws Exception {
        for (String path : java.util.List.of("/actuator/health", "/readyz", "/actuator/health/readiness",
                "/actuator/health/liveness")) {
            var request = new MockHttpServletRequest("GET", path);
            var response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);
            new NonApiAccessFilter(role).doFilter(request, response, chain);
            verify(chain).doFilter(request, response);
            assertThat(response.getStatus()).isEqualTo(200);
        }
        verifyNotFound(role, "POST", "/actuator/health");
        verifyNotFound(role, "GET", "/actuator/health/other");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/courses", "/openapi.json", "/index.html", "/actuator/health",
        "/actuator/env"})
    void apiRoleLeavesEveryPathToTheApplication(String path) throws Exception {
        var request = new MockHttpServletRequest("GET", path);
        var response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        new NonApiAccessFilter(AppRole.API).doFilter(request, response, chain);
        verify(chain).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void blockedResponseDoesNotLeakApplicationDetails() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/courses");
        var response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        new NonApiAccessFilter(AppRole.WORKER).doFilter(request, response, chain);
        verifyNoInteractions(chain);
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).contains("NOT_FOUND").doesNotContain("courses");
    }

    private static void verifyNotFound(AppRole role, String method, String path) throws Exception {
        var request = new MockHttpServletRequest(method, path);
        var response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        new NonApiAccessFilter(role).doFilter(request, response, chain);
        verifyNoInteractions(chain);
        assertThat(response.getStatus()).isEqualTo(404);
    }
}
