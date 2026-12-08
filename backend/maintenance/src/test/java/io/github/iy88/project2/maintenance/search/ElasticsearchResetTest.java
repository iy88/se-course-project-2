package io.github.iy88.project2.maintenance.search;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ElasticsearchResetTest {
    private static final String CLUSTER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".substring(0, 22);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ElasticsearchRest rest = mock(ElasticsearchRest.class);
    private final ElasticsearchReset reset = new ElasticsearchReset(rest, "rag-chunks-gdev-");

    @Test
    void failsPreflightWhenDeletePrivilegeIsMissing() {
        when(rest.send(any(Request.class))).thenAnswer(call -> {
            Request request = call.getArgument(0);
            return switch (request.getEndpoint()) {
                case "/" -> JSON.readTree("{\"cluster_uuid\":\"" + CLUSTER + "\"}");
                case "/_security/user/_has_privileges" -> JSON.readTree("{\"has_all_requested\":false}");
                default -> throw new AssertionError("Unexpected Elasticsearch request");
            };
        });

        assertThatThrownBy(reset::preview).isInstanceOf(IllegalStateException.class).hasMessageContaining("delete_index");
    }

    @Test
    void refusesDeletionWhenEndpointResolvesToAnotherCluster() {
        when(rest.send(any(Request.class))).thenAnswer(call -> {
            Request request = call.getArgument(0);
            if (!"GET".equals(request.getMethod()) || !"/".equals(request.getEndpoint())) {
                throw new AssertionError("Unexpected Elasticsearch write");
            }
            return JSON.readTree("{\"cluster_uuid\":\"different-cluster-uuid\"}");
        });

        var preview = new ElasticsearchReset.Preview(CLUSTER, List.of("rag-chunks-gdev-first"));
        assertThatThrownBy(() -> reset.clear(preview)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cluster changed");
    }

    @Test
    void refusesToUseOutOfScopeIndexReturnedByElasticsearch() {
        when(rest.send(any(Request.class))).thenAnswer(call -> {
            Request request = call.getArgument(0);
            return switch (request.getEndpoint()) {
                case "/" -> JSON.readTree("{\"cluster_uuid\":\"" + CLUSTER + "\"}");
                case "/_security/user/_has_privileges" -> JSON.readTree("{\"has_all_requested\":true}");
                case "/_resolve/index/rag-chunks-gdev-*" -> JSON.readTree("{\"indices\":[{\"name\":\"rag-chunks-gprod-x\"}]}");
                default -> throw new AssertionError("Unexpected Elasticsearch request");
            };
        });

        assertThatThrownBy(reset::preview).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outside the reset namespace");
    }
}
