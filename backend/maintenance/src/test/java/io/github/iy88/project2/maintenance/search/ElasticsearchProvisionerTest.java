package io.github.iy88.project2.maintenance.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.maintenance.config.ResetSettings;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.net.URI;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ElasticsearchProvisionerTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PREFIX = "rag-chunks-gdev-";
    private static final String ROLE = "project2-" + PREFIX + "runtime";
    private static final String RUNTIME = "runtime";
    private static final String RUNTIME_PASSWORD = "runtime-secret";
    private final ElasticsearchProvisioner.Settings settings = new ElasticsearchProvisioner.Settings(
            new ResetSettings.SearchTarget(URI.create("http://127.0.0.1:9200"), 5000, PREFIX),
            RUNTIME, RUNTIME_PASSWORD);

    @Test
    void upgradesKnownLegacyRoleAndPreservesTheExistingUser() throws Exception {
        var admin = mock(ElasticsearchRest.class);
        var runtime = mock(ElasticsearchRest.class);
        when(admin.find(any(Request.class))).thenAnswer(call -> roleAndUser(call.getArgument(0), """
                ["create_index","index","read","maintenance"]
                """));
        when(admin.send(any(Request.class))).thenReturn(JSON.readTree("{}"));
        configureRuntime(runtime, true);

        provisioner(admin, runtime).preview("admin", "admin-secret");
        verify(admin, never()).send(any(Request.class));
        provisioner(admin, runtime).initialize("admin", "admin-secret");

        var request = ArgumentCaptor.forClass(Request.class);
        verify(admin).send(request.capture());
        assertThat(request.getValue().getMethod()).isEqualTo("PUT");
        assertThat(request.getValue().getEndpoint()).isEqualTo("/_security/role/" + ROLE);
        verify(admin, never()).send(org.mockito.ArgumentMatchers.argThat(value ->
                value != null && value.getEndpoint().startsWith("/_security/user/")));
    }

    @Test
    void upgradesScopeCleanupRoleAndPreservesTheExistingUser() throws Exception {
        var admin = mock(ElasticsearchRest.class);
        var runtime = mock(ElasticsearchRest.class);
        when(admin.find(any(Request.class))).thenAnswer(call -> roleAndUser(call.getArgument(0), """
                ["create_index","index","read","maintenance","view_index_metadata","delete"]
                """));
        when(admin.send(any(Request.class))).thenReturn(JSON.readTree("{}"));
        configureRuntime(runtime, true);

        provisioner(admin, runtime).initialize("admin", "admin-secret");

        var request = ArgumentCaptor.forClass(Request.class);
        verify(admin).send(request.capture());
        assertThat(request.getValue().getMethod()).isEqualTo("PUT");
        assertThat(request.getValue().getEndpoint()).isEqualTo("/_security/role/" + ROLE);
        verify(admin, never()).send(org.mockito.ArgumentMatchers.argThat(value ->
                value != null && value.getEndpoint().startsWith("/_security/user/")));
    }

    @Test
    void leavesCurrentRoleUntouched() throws Exception {
        var admin = mock(ElasticsearchRest.class);
        var runtime = mock(ElasticsearchRest.class);
        when(admin.find(any(Request.class))).thenAnswer(call -> roleAndUser(call.getArgument(0), """
                ["create_index","index","read","maintenance","view_index_metadata","delete","delete_index"]
                """));
        configureRuntime(runtime, true);

        provisioner(admin, runtime).initialize("admin", "admin-secret");

        verify(admin, never()).send(any(Request.class));
    }

    @Test
    void refusesToOverwriteAnUnknownPrivilegeSet() throws Exception {
        var admin = mock(ElasticsearchRest.class);
        when(admin.find(any(Request.class))).thenAnswer(call -> roleAndUser(call.getArgument(0), """
                ["create_index","index","read","maintenance","delete_index"]
                """));

        assertThatThrownBy(() -> provisioner(admin, mock(ElasticsearchRest.class))
                .initialize("admin", "admin-secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("known Project2 privilege version");
        verify(admin, never()).send(any(Request.class));
    }

    private ElasticsearchProvisioner provisioner(ElasticsearchRest admin, ElasticsearchRest runtime) {
        return new ElasticsearchProvisioner(settings, (username, password) ->
                "admin".equals(username) ? admin : runtime);
    }

    private Optional<JsonNode> roleAndUser(Request request, String privileges) {
        if (request.getEndpoint().equals("/_security/role/" + ROLE)) {
            return Optional.of(JSON.readTree("""
                    {"%s":{"cluster":[],"indices":[{"names":["%s*"],"privileges":%s}]}}
                    """.formatted(ROLE, PREFIX, privileges)));
        }
        if (request.getEndpoint().equals("/_security/user/" + RUNTIME)) {
            return Optional.of(JSON.readTree("""
                    {"%s":{"enabled":true,"roles":["%s"]}}
                    """.formatted(RUNTIME, ROLE)));
        }
        throw new AssertionError("Unexpected admin read: " + request.getEndpoint());
    }

    private static void configureRuntime(ElasticsearchRest runtime, boolean expectedHasPrivileges) throws Exception {
        var privilegeCalls = new AtomicInteger();
        when(runtime.send(any(Request.class))).thenAnswer(call -> {
            Request request = call.getArgument(0);
            return switch (request.getEndpoint()) {
                case "/_security/_authenticate" -> JSON.readTree("""
                        {"username":"%s","roles":["%s"],"authentication_realm":{"type":"native"}}
                        """.formatted(RUNTIME, ROLE));
                case "/_security/user/_has_privileges" -> JSON.readTree("{\"has_all_requested\":%s}"
                        .formatted(privilegeCalls.getAndIncrement() == 0 && expectedHasPrivileges));
                default -> throw new AssertionError("Unexpected runtime request: " + request.getEndpoint());
            };
        });
    }
}
