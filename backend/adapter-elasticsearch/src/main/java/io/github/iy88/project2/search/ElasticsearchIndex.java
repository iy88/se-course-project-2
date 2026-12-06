package io.github.iy88.project2.search;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ElasticsearchIndex implements SearchIndex, AutoCloseable {
    private static final ContentType NDJSON = ContentType.create("application/x-ndjson", StandardCharsets.UTF_8);
    private final ElasticsearchRest rest;
    private final JsonMapper json = JsonMapper.builder().build();

    public ElasticsearchIndex(URI endpoint, String username, String password, int timeoutMillis) {
        rest = new ElasticsearchRest(endpoint, username, password, timeoutMillis);
    }

    @Override
    public void create(String index, int dimensions) {
        var fields = Stream.of("document_kind", "chunk_id", "scope_key", "build_attempt",
                "material_id", "material_version_id", "material_file_id", "embedding_generation", "chunk_digest")
                .collect(Collectors.toMap(name -> name, name -> Map.<String, Object>of("type", "keyword")));
        fields.put("publication_epoch", Map.of("type", "long"));
        fields.put("source_revision", Map.of("type", "long"));
        fields.put("chunk_count", Map.of("type", "integer"));
        for (String field : List.of("title", "section", "body")) {
            fields.put(field, Map.of("type", "text", "analyzer", "cjk"));
        }
        fields.put("embedding", Map.of("type", "dense_vector", "dims", dimensions, "similarity", "cosine",
                "index", true, "index_options", Map.of("type", "hnsw", "m", 16, "ef_construction", 100)));
        JsonNode result = request("PUT", path(index), Map.of(
                "settings", Map.of("number_of_shards", 1, "number_of_replicas", 0),
                "mappings", Map.of("dynamic", "strict", "properties", fields)));
        if (!result.path("acknowledged").asBoolean(false)) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "index creation not acknowledged");
        }
    }

    @Override
    public void write(String index, List<Document> documents) {
        var request = new Request("POST", path(index) + "/_bulk");
        request.addParameter("refresh", "wait_for");
        if (documents.isEmpty()) {
            return;
        }
        var ndjson = new StringBuilder();
        for (var document : documents) {
            ndjson.append(json.writeValueAsString(Map.of("index", Map.of("_id", document.id())))).append('\n');
            ndjson.append(json.writeValueAsString(document.fields())).append('\n');
        }
        JsonNode response = exchange(request, new StringEntity(ndjson.toString(), NDJSON));
        JsonNode items = response.path("items");
        if (!items.isArray() || items.size() != documents.size()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete bulk response");
        }
        for (int position = 0; position < items.size(); position++) {
            JsonNode item = items.get(position).path("index");
            int status = item.path("status").asInt(0);
            if (status < 200 || status >= 300 || item.has("error")) {
                throw new SearchFailure(SearchFailure.Kind.BULK_ITEM, "item " + position + " HTTP " + status);
            }
        }
    }

    @Override
    public void refresh(String index) {
        requireCompleteShards(request("POST", path(index) + "/_refresh", null));
    }

    @Override
    public List<Hit> bm25(String index, String text, List<String> scopes, int limit) {
        return search(index, scopes, limit, "query", Map.of("bool", Map.of("filter", filters(scopes),
                "must", Map.of("multi_match", Map.of("query", text, "type", "cross_fields",
                        "fields", List.of("title", "section", "body"))))));
    }

    @Override
    public List<Hit> knn(String index, float[] vector, List<String> scopes, int limit, int candidates) {
        return search(index, scopes, limit, "knn", Map.of("field", "embedding", "query_vector", vector,
                "k", limit, "num_candidates", candidates, "filter", filters(scopes)));
    }

    private static List<Map<String, ?>> filters(List<String> scopes) {
        return List.of(Map.of("term", Map.of("document_kind", "chunk")),
                Map.of("terms", Map.of("scope_key", scopes)));
    }

    private List<Hit> search(String index, List<String> scopes, int limit, String clause, Map<String, ?> query) {
        var request = new Request("POST", path(index) + "/_search");
        request.addParameter("allow_partial_search_results", "false");
        if (scopes.isEmpty()) {
            return List.of();
        }
        JsonNode response = exchange(request, jsonEntity(Map.of(
                "size", limit, "_source", List.of("chunk_id"), clause, query)));
        requireCompleteShards(response);
        JsonNode hits = response.path("hits").path("hits");
        if (response.path("timed_out").asBoolean(true) || !hits.isArray()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete search response");
        }
        return hits.valueStream().map(ElasticsearchIndex::readHit).toList();
    }

    private static Hit readHit(JsonNode hit) {
        JsonNode id = hit.path("_id");
        JsonNode chunkId = hit.path("_source").path("chunk_id");
        JsonNode score = hit.path("_score");
        if (!id.isString() || !chunkId.isString() || !score.isNumber()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "invalid search hit");
        }
        return new Hit(id.asText(), chunkId.asText(), score.asDouble());
    }

    private static void requireCompleteShards(JsonNode response) {
        if (response.path("_shards").path("failed").asInt(-1) != 0) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete shard response");
        }
    }

    private JsonNode request(String method, String endpoint, Map<String, ?> body) {
        return exchange(new Request(method, endpoint), body == null ? null : jsonEntity(body));
    }

    private StringEntity jsonEntity(Map<String, ?> body) {
        return new StringEntity(json.writeValueAsString(body), ContentType.APPLICATION_JSON);
    }

    private JsonNode exchange(Request request, StringEntity body) {
        request.setEntity(body);
        return rest.send(request);
    }

    private static String path(String index) {
        if (!index.matches("[a-z0-9][a-z0-9_-]{0,199}")) {
            throw new IllegalArgumentException("Elasticsearch requires a single concrete index name");
        }
        return "/" + index;
    }

    @Override
    public void close() throws IOException {
        rest.close();
    }
}
