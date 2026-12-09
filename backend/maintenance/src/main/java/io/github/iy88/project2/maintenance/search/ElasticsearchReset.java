package io.github.iy88.project2.maintenance.search;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import io.github.iy88.project2.search.ElasticsearchRest;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ElasticsearchReset {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ElasticsearchRest rest;
    private final String prefix;

    public ElasticsearchReset(ElasticsearchRest rest, String prefix) {
        this.rest = rest;
        this.prefix = prefix;
    }

    public Preview preview() {
        String cluster = clusterUuid();
        var privileges = new Request("POST", "/_security/user/_has_privileges");
        privileges.setJsonEntity(JSON.writeValueAsString(Map.of("index", List.of(
                Map.of("names", List.of(prefix + "*"), "privileges", List.of("view_index_metadata", "delete_index"))))));
        if (!rest.send(privileges).path("has_all_requested").asBoolean(false)) {
            throw new IllegalStateException("Elasticsearch reset requires view_index_metadata and delete_index for its prefix");
        }
        return new Preview(cluster, indexes());
    }

    public int clear(Preview preview) {
        if (!preview.clusterUuid().equals(clusterUuid())) {
            throw new IllegalStateException("Elasticsearch cluster changed since reset preflight");
        }
        for (String index : preview.indexes()) {
            var delete = new Request("DELETE", "/" + requireIndex(index));
            delete.addParameter("expand_wildcards", "none");
            delete.addParameter("ignore_unavailable", "true");
            if (!rest.send(delete).path("acknowledged").asBoolean(false)) {
                throw new IllegalStateException("Elasticsearch index deletion was not acknowledged");
            }
        }
        if (!indexes().isEmpty()) {
            throw new IllegalStateException("Elasticsearch reset namespace is not empty");
        }
        return preview.indexes().size();
    }

    private String clusterUuid() {
        String uuid = rest.send(new Request("GET", "/")).path("cluster_uuid").asText("");
        if (!uuid.matches("[A-Za-z0-9_-]{22}")) {
            throw new IllegalStateException("Elasticsearch reset requires a valid cluster UUID");
        }
        return uuid;
    }

    private List<String> indexes() {
        var resolve = new Request("GET", "/_resolve/index/" + prefix + "*");
        resolve.addParameter("expand_wildcards", "all");
        resolve.addParameter("allow_no_indices", "true");
        JsonNode response = rest.send(resolve);
        JsonNode indices = response.path("indices");
        if (!indices.isArray()) {
            throw new IllegalStateException("Elasticsearch reset received an invalid index list");
        }
        return indices.valueStream().map(index -> requireIndex(index.path("name").asText(""))).sorted().toList();
    }

    private String requireIndex(String name) {
        if (!name.startsWith(prefix) || !name.matches("rag-chunks-g[a-z0-9][a-z0-9_-]{0,199}")) {
            throw new IllegalStateException("Elasticsearch returned an index outside the reset namespace");
        }
        return name;
    }

    public record Preview(String clusterUuid, List<String> indexes) {}
}
