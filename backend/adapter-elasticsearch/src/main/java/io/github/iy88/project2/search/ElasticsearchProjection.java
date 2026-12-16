package io.github.iy88.project2.search;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ElasticsearchProjection implements SearchProjection, AutoCloseable {
    private static final ContentType NDJSON = ContentType.create("application/x-ndjson", StandardCharsets.UTF_8);
    private static final List<String> SOURCE_FIELDS = List.of("chunk_id", "document_kind", "course_id",
            "content_id", "section_id", "material_id", "material_version_id", "title", "body", "section",
            "source_kind", "source_locator");
    private final ElasticsearchRest rest;
    private final JsonMapper json = JsonMapper.builder().build();

    public ElasticsearchProjection(URI endpoint, String username, String password, int timeoutMillis) {
        rest = new ElasticsearchRest(endpoint, username, password, timeoutMillis);
    }

    @Override
    public void ensureIndex(String index, int dimensions) {
        String endpoint = path(index) + "/_mapping";
        var mapping = rest.find(new Request("GET", endpoint));
        if (mapping.isEmpty()) {
            create(index, dimensions);
            return;
        }
        JsonNode dims = mapping.get().path(index).path("mappings").path("properties").path("embedding").path("dims");
        if (!dims.isInt() || dims.asInt() != dimensions) {
            throw new SearchFailure(SearchFailure.Kind.REQUEST, "index vector dimension does not match configuration");
        }
    }

    @Override
    public boolean exists(String index) {
        try {
            return rest.find(new Request("GET", path(index) + "/_mapping")).isPresent();
        } catch (SearchFailure failure) {
            if (failure.kind() != SearchFailure.Kind.AUTHORIZATION) {
                throw failure;
            }
            var count = new Request("POST", path(index) + "/_count");
            count.setJsonEntity("{\"query\":{\"match_all\":{}}}");
            return rest.find(count).isPresent();
        }
    }

    private void create(String index, int dimensions) {
        var fields = Stream.of("document_kind", "chunk_id", "scope_key", "build_attempt", "model_generation",
                "subject_id", "candidate_id", "course_id", "content_id", "chapter_id", "section_id", "material_id",
                "material_version_id", "file_id", "source_kind", "source_locator", "chunk_digest",
                "document_digest")
                .collect(Collectors.toMap(name -> name, name -> Map.<String, Object>of("type", "keyword")));
        fields.put("publication_epoch", Map.of("type", "long"));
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
    public void write(String index, List<SearchIndex.Document> documents) {
        if (documents.isEmpty()) {
            return;
        }
        var request = new Request("POST", path(index) + "/_bulk");
        request.addParameter("refresh", "wait_for");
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
    public List<Hit> bm25(String index, Query query) {
        // Equal scores keep one order for a given index state, so a page does not move after a merge.
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("query", Map.of("bool", Map.of("filter", filters(query),
                "must", Map.of("multi_match", Map.of("query", query.text(), "type", "cross_fields",
                        "fields", List.of("title^2", "section", "body"))))));
        body.put("sort", List.of("_score", "scope_key", "chunk_id"));
        return search(index, query, body);
    }

    @Override
    public List<Hit> knn(String index, Query query) {
        return search(index, query, Map.of("knn", Map.of("field", "embedding", "query_vector", query.vector(),
                "k", query.limit(), "num_candidates", query.candidates(), "filter", filters(query))));
    }

    private static List<Map<String, ?>> filters(Query query) {
        return List.of(Map.of("terms", Map.of("document_kind", query.documentKinds().stream().sorted().toList())),
                Map.of("terms", Map.of("scope_key", query.scopes())),
                Map.of("term", Map.of("model_generation", query.modelGeneration())));
    }

    private List<Hit> search(String index, Query query, Map<String, ?> body) {
        var request = new Request("POST", path(index) + "/_search");
        request.addParameter("allow_partial_search_results", "false");
        Map<String, Object> search = new java.util.LinkedHashMap<>();
        search.put("size", query.limit());
        search.put("_source", SOURCE_FIELDS);
        search.putAll(body);
        JsonNode response = exchange(request, jsonEntity(search));
        requireCompleteShards(response);
        JsonNode hits = response.path("hits").path("hits");
        if (response.path("timed_out").asBoolean(true) || !hits.isArray()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete search response");
        }
        return hits.valueStream().map(ElasticsearchProjection::readHit).toList();
    }

    private static Hit readHit(JsonNode hit) {
        JsonNode source = hit.path("_source");
        JsonNode score = hit.path("_score");
        String documentId = text(hit, "_id");
        String chunkId = text(source, "chunk_id");
        if (documentId == null || chunkId == null || !score.isNumber()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "invalid search hit");
        }
        return new Hit(documentId, chunkId, text(source, "document_kind"), text(source, "course_id"),
                text(source, "content_id"), text(source, "section_id"), text(source, "material_id"),
                text(source, "material_version_id"), text(source, "title"), text(source, "body"),
                text(source, "section"), text(source, "source_kind"), text(source, "source_locator"),
                score.asDouble());
    }

    @Override
    public Manifest verify(String index, String scope) {
        JsonNode countResponse = request("POST", path(index) + "/_count", Map.of(
                "query", Map.of("term", Map.of("scope_key", scope))));
        requireCompleteShards(countResponse);
        int documentCount = countResponse.path("count").asInt(-1);
        if (documentCount < 1) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope has no manifest");
        }
        var manifestRequest = new Request("POST", path(index) + "/_search");
        manifestRequest.addParameter("allow_partial_search_results", "false");
        JsonNode response = exchange(manifestRequest, jsonEntity(Map.of("size", 2, "_source",
                List.of("chunk_count", "chunk_digest"),
                "query", Map.of("bool", Map.of("filter", List.of(
                        Map.of("term", Map.of("scope_key", scope)),
                        Map.of("term", Map.of("document_kind", "manifest"))))))));
        requireCompleteSearch(response);
        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isArray() || hits.size() != 1) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope requires exactly one manifest");
        }
        JsonNode source = hits.get(0).path("_source");
        int chunkCount = source.path("chunk_count").asInt(-1);
        String digest = text(source, "chunk_digest");
        if (chunkCount < 0 || digest == null || documentCount != chunkCount + 1) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "manifest and scope count differ");
        }
        if (chunkCount > 10_000) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope is too large to verify safely");
        }
        var documentsRequest = new Request("POST", path(index) + "/_search");
        documentsRequest.addParameter("allow_partial_search_results", "false");
        JsonNode documents = exchange(documentsRequest, jsonEntity(Map.of("size", Math.max(1, chunkCount),
                "track_total_hits", true, "_source", List.of("chunk_id", "document_digest"),
                "query", Map.of("bool", Map.of("filter", List.of(
                        Map.of("term", Map.of("scope_key", scope))),
                        "must_not", List.of(Map.of("term", Map.of("document_kind", "manifest"))))))));
        requireCompleteSearch(documents);
        JsonNode documentHits = documents.path("hits").path("hits");
        if (!documentHits.isArray() || documentHits.size() != chunkCount
                || documents.path("hits").path("total").path("value").asInt(-1) != chunkCount) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope document count is incomplete");
        }
        List<String> lines = new ArrayList<>();
        for (JsonNode hit : documentHits) {
            JsonNode fields = hit.path("_source");
            String chunkId = text(fields, "chunk_id");
            String documentDigest = text(fields, "document_digest");
            if (chunkId == null || documentDigest == null) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope document lacks verification fields");
            }
            lines.add(chunkId + ":" + documentDigest);
        }
        lines.sort(String::compareTo);
        if (!digestLines(lines).equals(digest)) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope document digest differs from manifest");
        }
        return new Manifest(chunkCount, digest, documentCount - 1);
    }

    private static String digestLines(List<String> lines) {
        try {
            byte[] bytes = String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(bytes));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public int deleteScope(String index, String scope) {
        var request = new Request("POST", path(index) + "/_delete_by_query");
        request.addParameter("refresh", "true");
        request.addParameter("conflicts", "proceed");
        JsonNode response = exchange(request, jsonEntity(Map.of(
                "query", Map.of("term", Map.of("scope_key", scope)))));
        JsonNode failures = response.path("failures");
        if (!failures.isArray() || failures.size() != 0) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope deletion reported failures");
        }
        JsonNode deleted = response.path("deleted");
        if (!deleted.isNumber()) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "scope deletion is unknown");
        }
        return deleted.asInt();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() && !value.asText().isBlank() ? value.asText() : null;
    }

    private static void requireCompleteShards(JsonNode response) {
        if (response.path("_shards").path("failed").asInt(-1) != 0) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete shard response");
        }
    }

    private static void requireCompleteSearch(JsonNode response) {
        requireCompleteShards(response);
        if (response.path("timed_out").asBoolean(true) || response.path("terminated_early").asBoolean(false)) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "incomplete search response");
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
