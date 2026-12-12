package io.github.iy88.project2.maintenance.search;

import io.github.iy88.project2.maintenance.config.ResetSettings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchIndex;
import io.github.iy88.project2.search.ElasticsearchProjection;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchIndex;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ElasticsearchResetIT {

    @Test
    void initializesRuntimeAccountAndResetsOnlyScopedIndices() throws IOException {
        String url = System.getenv("SK07_ES_TEST_URL");
        assumeTrue(url != null, "Set SK07_ES_TEST_URL for the isolated Elasticsearch reset probe");
        URI endpoint = URI.create(url);
        assertThat(endpoint.getHost()).isIn("127.0.0.1", "[::1]");
        String username = System.getenv("SK07_ES_TEST_USERNAME");
        String password = System.getenv("SK07_ES_TEST_PASSWORD");
        String nonce = UUID.randomUUID().toString();
        String prefix = "rag-chunks-gsk07-" + nonce + "-";
        String open = prefix + "open";
        String closed = prefix + "closed";
        String retired = prefix + "retired";
        String neighbor = "rag-chunks-gsk07-other-" + nonce;
        String runtimeUser = "project2-sk07-runtime-" + nonce;
        String runtimePassword = UUID.randomUUID().toString();
        var scope = new ResetSettings.SearchTarget(endpoint, 5000, prefix);
        var initializer = new ElasticsearchProvisioner(new ElasticsearchProvisioner.Settings(
                scope, runtimeUser, runtimePassword));

        try (var admin = new ElasticsearchRest(endpoint, username, password, 5000);
                var search = new ElasticsearchIndex(endpoint, username, password, 5000)) {
            try {
                var legacyRole = new Request("PUT", "/_security/role/" + initializer.roleName());
                legacyRole.setJsonEntity("""
                        {"cluster":[],"indices":[{"names":["%s*"],"privileges":[
                        "create_index","index","read","maintenance"]}]}
                        """.formatted(prefix));
                admin.send(legacyRole);
                initializer.initialize(username, password);
                initializer.initialize(username, password);
                var wrongPassword = new ElasticsearchProvisioner(new ElasticsearchProvisioner.Settings(
                        scope, runtimeUser, UUID.randomUUID().toString()));
                assertThatThrownBy(() -> wrongPassword.initialize(username, password))
                        .isInstanceOfSatisfying(SearchFailure.class,
                                failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.AUTHENTICATION));
                try (var runtime = new ElasticsearchIndex(endpoint, runtimeUser, runtimePassword, 5000);
                        var runtimeRest = new ElasticsearchRest(endpoint, runtimeUser, runtimePassword, 5000)) {
                    runtime.create(open, 3);
                    runtime.create(closed, 3);
                    runtime.write(open, List.of(new SearchIndex.Document("doc", Map.of(
                            "document_kind", "chunk", "chunk_id", "chunk", "scope_key", "scope", "body", "synthetic"))));
                    runtime.refresh(open);
                    assertThat(runtime.bm25(open, "synthetic", List.of("scope"), 1)).hasSize(1);
                    assertHasPrivileges(runtimeRest, prefix, List.of(
                            "create_index", "index", "read", "maintenance", "view_index_metadata", "delete", "delete_index"));
                    try (var projection = new ElasticsearchProjection(
                            endpoint, runtimeUser, runtimePassword, 5000)) {
                        assertThat(projection.deleteScope(open, "scope")).isEqualTo(1);
                    }
                    runtime.refresh(open);
                    assertThat(runtime.bm25(open, "synthetic", List.of("scope"), 1)).isEmpty();
                    runtime.create(retired, 3);
                    assertThat(runtimeRest.send(new Request("DELETE", "/" + retired))
                            .path("acknowledged").asBoolean()).isTrue();
                    assertNotHasPrivileges(runtimeRest, "rag-chunks-goutside-test-", List.of("delete_index"));
                }
                search.create(neighbor, 3);
                admin.send(new Request("POST", "/" + closed + "/_close"));
                var reset = new ElasticsearchReset(admin, prefix);
                var preview = reset.preview();
                assertThat(preview.indexes()).containsExactly(closed, open);
                assertThat(admin.send(new Request("GET", "/" + open)).has(open)).isTrue();
                assertThat(reset.clear(preview)).isEqualTo(2);
                assertThat(reset.clear(reset.preview())).isZero();
                assertThat(admin.send(new Request("GET", "/" + neighbor)).has(neighbor)).isTrue();
                initializer.initialize(username, password);
            } finally {
                deleteCreatedTargets(admin, List.of(open, closed, retired, neighbor),
                        List.of(runtimeUser), List.of(initializer.roleName()));
            }
        }
    }

    private static void assertHasPrivileges(ElasticsearchRest runtime, String prefix, List<String> privileges) {
        assertThat(hasPrivileges(runtime, prefix, privileges)).isTrue();
    }

    private static void assertNotHasPrivileges(ElasticsearchRest runtime, String prefix, List<String> privileges) {
        assertThat(hasPrivileges(runtime, prefix, privileges)).isFalse();
    }

    private static boolean hasPrivileges(ElasticsearchRest runtime, String prefix, List<String> privileges) {
        var request = new Request("POST", "/_security/user/_has_privileges");
        request.setJsonEntity(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(
                Map.of("index", List.of(Map.of("names", List.of(prefix + "*"), "privileges", privileges)))));
        return runtime.send(request).path("has_all_requested").asBoolean(false);
    }

    private static void deleteCreatedTargets(ElasticsearchRest admin, List<String> indices,
            List<String> users, List<String> roles) {
        for (String index : indices) {
            var delete = new Request("DELETE", "/" + index);
            delete.addParameter("ignore_unavailable", "true");
            admin.send(delete);
        }
        for (String user : users) {
            admin.find(new Request("DELETE", "/_security/user/" + user));
        }
        for (String role : roles) {
            admin.find(new Request("DELETE", "/_security/role/" + role));
        }
    }
}
