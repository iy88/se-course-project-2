package edu.project2.rag;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.ResponseException;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import edu.project2.rag.model.ModelGateway;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
final class ElasticSearchIndex implements AutoCloseable {
    private static final int BATCH_SIZE = 512;
    private static final int RRF_CONSTANT = 60;
    private final Rest5Client client;
    private final JsonMapper json;
    private final String index;
    private final String authorization;

    ElasticSearchIndex(JsonMapper json, @Value("${rag.es-url}") URI url,
            @Value("${rag.es-user}") String user, @Value("${rag.es-password}") String password,
            @Value("${rag.es-index}") String index) {
        if (user.isBlank() || password.isBlank()) {
            throw new IllegalStateException("请在 MVP .env 中配置 RAG_ES_USER 和 RAG_ES_PASSWORD。");
        }
        if (!index.matches("[a-z0-9][a-z0-9_-]{0,199}")) {
            throw new IllegalStateException("RAG_ES_INDEX 必须是单个有效的 Elasticsearch 索引名。");
        }
        this.json = json;
        this.index = index;
        authorization = "Basic " + Base64.getEncoder()
                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        client = Rest5Client.builder(url).build();
    }

    void createIndex() {
        if (request("HEAD", "/" + index, null, null, true) != null) {
            return;
        }
        request("PUT", "/" + index, Map.of(
                "settings", Map.of("number_of_shards", 1, "number_of_replicas", 0),
                "mappings", Map.of("dynamic", "strict", "properties", Map.of(
                        "chunk_id", Map.of("type", "keyword"),
                        "scope", Map.of("type", "keyword"),
                        "title", Map.of("type", "text", "analyzer", "cjk"),
                        "section", Map.of("type", "text", "analyzer", "cjk"),
                        "body", Map.of("type", "text", "analyzer", "cjk"),
                        "embedding", Map.of("type", "dense_vector", "dims", ModelGateway.DIMENSIONS,
                                "similarity", "cosine", "index", true)))),
                null, false);
    }

    void publish(JdbcClient jdbc, String generation, UUID version) {
        String after = "";
        while (true) {
            var rows = jdbc.sql("""
                    SELECT chunk_id, source_title, section_title, body, embedding
                    FROM rag_mvp_chunks
                    WHERE generation = :generation AND chunk_id > :after
                      AND (CAST(:version AS text) IS NULL OR starts_with(chunk_id, CAST(:version AS text) || ':'))
                    ORDER BY chunk_id
                    LIMIT :limit
                    """).param("generation", generation).param("version", version)
                    .param("after", after).param("limit", BATCH_SIZE)
                    .query((rs, row) -> new Projection(rs.getString("chunk_id"), rs.getString("source_title"),
                            rs.getString("section_title"), rs.getString("body"), rs.getString("embedding"))).list();
            if (rows.isEmpty()) {
                break;
            }
            after = rows.getLast().id();
            var body = new StringBuilder();
            for (var row : rows) {
                body.append(json.writeValueAsString(Map.of("index", Map.of("_id", key(generation, row.id())))))
                        .append('\n')
                        .append(json.writeValueAsString(Map.of("chunk_id", row.id(), "title", row.title(),
                                "section", row.section(), "body", row.body(),
                                "scope", scope(generation, row.id()),
                                "embedding", json.readTree(row.embedding()))))
                        .append('\n');
            }
            var result = request("POST", "/" + index + "/_bulk", null, body.toString(), false);
            if (result.path("errors").asBoolean(true)) {
                var error = result.path("items").valueStream()
                        .map(item -> item.path("index").path("error").path("type").asText())
                        .filter(type -> !type.isEmpty()).findFirst().orElse("unknown");
                throw new IllegalStateException("Elasticsearch 批量写入失败：" + error);
            }
        }
        if (!after.isEmpty()) {
            request("POST", "/" + index + "/_refresh", null, null, false);
        }
    }

    List<Document> find(String text, float[] vector, List<String> activeScopes, int limit) {
        var filter = Map.of("terms", Map.of("scope", activeScopes));
        var fields = List.of("chunk_id", "title", "section", "body");
        var lexical = Map.of("size", limit, "_source", fields, "query", Map.of("bool", Map.of(
                "filter", filter, "must", Map.of("multi_match", Map.of("query", text,
                        "fields", List.of("title", "section", "body"),
                        "type", "cross_fields", "operator", "or")))));
        var semantic = Map.of("size", limit, "_source", fields, "knn",
                Map.of("field", "embedding", "query_vector", vector, "k", limit,
                        "num_candidates", limit * 8, "filter", filter));
        String searches = "{}\n" + json.writeValueAsString(lexical) + "\n{}\n"
                + json.writeValueAsString(semantic) + "\n";
        var responses = request("POST", "/" + index + "/_msearch", null, searches, false).path("responses");
        if (responses.size() != 2) {
            throw new IllegalStateException("Elasticsearch 混合召回返回了不完整的响应。");
        }
        var scores = new HashMap<String, Double>();
        var sources = new HashMap<String, JsonNode>();
        for (var result : responses) {
            if (result.has("error") || result.path("timed_out").asBoolean() || result.path("_shards").path("failed").asInt() > 0) {
                throw new IllegalStateException("Elasticsearch 返回了不完整的召回结果。");
            }
            int rank = 0;
            for (var hit : result.path("hits").path("hits")) {
                String id = hit.path("_id").asText();
                sources.put(id, hit.path("_source"));
                scores.merge(id, 1.0 / (RRF_CONSTANT + ++rank), Double::sum);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(entry -> sources.get(entry.getKey()).path("chunk_id").asText()))
                .limit(limit)
                .map(entry -> {
                    var source = sources.get(entry.getKey());
                    return Document.builder().id(source.path("chunk_id").asText()).text(source.path("body").asText())
                            .metadata(Map.of("title", source.path("title").asText(),
                                    "section", source.path("section").asText()))
                            .score(entry.getValue() * (RRF_CONSTANT + 1) / 2).build();
                }).toList();
    }

    private JsonNode request(String method, String path, Object body, String bulk, boolean allowMissing) {
        var request = new Request(method, path);
        request.setOptions(request.getOptions().toBuilder().addHeader("Authorization", authorization));
        if (bulk != null) {
            request.setEntity(new StringEntity(bulk, ContentType.create("application/x-ndjson", StandardCharsets.UTF_8)));
        }
        if (body != null) {
            request.setJsonEntity(json.writeValueAsString(body));
        }
        try {
            var response = client.performRequest(request);
            if (response.getEntity() == null) {
                return json.createObjectNode();
            }
            try (var stream = response.getEntity().getContent()) {
                return json.readTree(stream);
            }
        }
        catch (ResponseException e) {
            int status = e.getResponse().getStatusCode();
            if (allowMissing && status == 404) {
                return null;
            }
            throw new IllegalStateException("Elasticsearch 请求失败（HTTP " + status + "）。");
        }
        catch (IOException e) {
            throw new IllegalStateException("无法连接 Elasticsearch 或读取响应。", e);
        }
    }

    static String scope(String generation, String id) {
        int separator = id.indexOf(':');
        return separator < 0 ? generation : generation + "/" + id.substring(0, separator);
    }

    private static String key(String generation, String id) {
        try {
            byte[] key = (generation + "\0" + id).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws IOException {
        client.close();
    }

    private record Projection(String id, String title, String section, String body, String embedding) {}
}
