package io.github.iy88.project2.maintenance.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.maintenance.config.ResetSettings;
import io.github.iy88.project2.search.ElasticsearchIndexNames;
import io.github.iy88.project2.search.ElasticsearchProjection;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.SearchProjection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

// TODO(#78, #79): Replace this manual acceptance probe with a production diagnostics command once
// the merged index lifecycle can generate and clean the same exact-scope evidence.
/** Reads the authorized maintenance prefix through the project loader and probes one exact index. */
class AcceptanceElasticsearchPrefixProbe {
    @Test
    void findsTheAuthorizedRuntimeIndexPrefixAndProbesRealProjectionOperations() throws Exception {
        String file = System.getProperty("i0203.envFile");
        assumeTrue(file != null && !file.isBlank(), "Set -Di0203.envFile to the authorized dev environment file");
        var properties = ResetSettings.loadProperties(Path.of(file), System.getenv());
        assertThat(properties.getProperty("APP_ENV")).isEqualTo("dev");
        String prefix = ElasticsearchIndexNames.requirePrefix(
                ResetSettings.required(properties, "ELASTICSEARCH_INDEX_PREFIX"));
        URI endpoint = URI.create(ResetSettings.required(properties, "ELASTICSEARCH_URL"));
        assertThat(endpoint.getHost()).isIn("127.0.0.1", "[::1]");
        String group = properties.getProperty("EMBEDDING_QUOTA_GROUP", "");
        String index = prefix + "i0203-probe-" + UUID.randomUUID().toString().replace("-", "");
        String scope = "i0203-probe-scope";
        int dimensions = Integer.parseInt(ResetSettings.required(properties, "EMBEDDING_DIMENSIONS"));
        int timeout = Integer.parseInt(ResetSettings.required(properties, "ELASTICSEARCH_TIMEOUT_MS"));
        checkPrivileges(properties, endpoint, timeout, prefix);
        try (var projection = new ElasticsearchProjection(endpoint,
                ResetSettings.required(properties, "ELASTICSEARCH_USERNAME"),
                ResetSettings.required(properties, "ELASTICSEARCH_PASSWORD"), timeout)) {
            projection.ensureIndex(index, dimensions);
            float[] vector = new float[dimensions];
            vector[0] = 1;
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("document_kind", "chunk");
            fields.put("chunk_id", "probe");
            fields.put("scope_key", scope);
            fields.put("build_attempt", 1L);
            fields.put("model_generation", "i0203-probe");
            fields.put("subject_id", UUID.randomUUID().toString());
            fields.put("candidate_id", UUID.randomUUID().toString());
            fields.put("publication_epoch", 1L);
            fields.put("title", "合成探针");
            fields.put("body", "传感器漂移补偿");
            fields.put("section", "");
            fields.put("source_kind", "SECTION");
            fields.put("source_locator", "probe");
            fields.put("document_digest", "probe");
            fields.put("embedding", vector);
            projection.write(index, List.of(new SearchIndex.Document("i0203-probe-doc", fields)));
            projection.refresh(index);
            assertThat(projection.bm25(index, new SearchProjection.Query(Set.of("chunk"), List.of(scope),
                    "i0203-probe", "传感器", null, 1, 4))).isNotEmpty();
            assertThat(projection.knn(index, new SearchProjection.Query(Set.of("chunk"), List.of(scope),
                    "i0203-probe", "传感器", vector, 1, 4))).isNotEmpty();
            String digest = sha256("probe:probe");
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("document_kind", "manifest");
            manifest.put("chunk_id", "manifest");
            manifest.put("scope_key", scope);
            manifest.put("build_attempt", 1L);
            manifest.put("model_generation", "i0203-probe");
            manifest.put("subject_id", UUID.randomUUID().toString());
            manifest.put("candidate_id", UUID.randomUUID().toString());
            manifest.put("publication_epoch", 1L);
            manifest.put("chunk_count", 1);
            manifest.put("chunk_digest", digest);
            projection.write(index, List.of(new SearchIndex.Document("i0203-probe-manifest", manifest)));
            projection.refresh(index);
            assertThat(projection.verify(index, scope).chunkDigest()).isEqualTo(digest);
            Map<String, Object> tampered = new LinkedHashMap<>(fields);
            tampered.put("document_digest", "wrong");
            projection.write(index, List.of(new SearchIndex.Document("i0203-probe-doc", tampered)));
            projection.refresh(index);
            assertThatThrownBy(() -> projection.verify(index, scope))
                    .isInstanceOf(io.github.iy88.project2.search.SearchFailure.class);
            System.out.println("i0203 ES prefix probe: authorized; real projection write/refresh/BM25/kNN and "
                    + "same-count wrong-digest rejection OK; index=" + index
                    + "; the runtime role cannot delete whole indexes, while exact-scope cleanup requires "
                    + "the current role provisioned by es init");
            System.out.println("i0203 ES prefix probe: configured ELASTICSEARCH_INDEX_PREFIX=" + prefix
                    + "; embedding quota group=" + group);
        } finally {
            try (var rest = new ElasticsearchRest(endpoint,
                    ResetSettings.required(properties, "ELASTICSEARCH_USERNAME"),
                    ResetSettings.required(properties, "ELASTICSEARCH_PASSWORD"),
                    Integer.parseInt(ResetSettings.required(properties, "ELASTICSEARCH_TIMEOUT_MS")))) {
                rest.send(new co.elastic.clients.transport.rest5_client.low_level.Request("DELETE", "/" + index));
            } catch (RuntimeException failure) {
                System.out.println("i0203 ES prefix probe: index cleanup failed (" + failure.getClass().getSimpleName()
                        + "); index=" + index);
            }
        }
        var handoff = Path.of("/Users/iy88/Work/SE/issue-81-search-acceptance");
        Files.createDirectories(handoff);
        Files.writeString(handoff.resolve("acceptance-es.properties"),
                "ELASTICSEARCH_INDEX_PREFIX=" + prefix + "\n");
    }

    private static void checkPrivileges(java.util.Properties properties, URI endpoint, int timeout, String prefix)
            throws java.io.IOException {
        try (var rest = new ElasticsearchRest(endpoint,
                ResetSettings.required(properties, "ELASTICSEARCH_USERNAME"),
                ResetSettings.required(properties, "ELASTICSEARCH_PASSWORD"), timeout)) {
            try {
                var privileges = new co.elastic.clients.transport.rest5_client.low_level.Request("POST",
                        "/_security/user/_has_privileges");
                privileges.setJsonEntity("{\"index\":[{\"names\":[\"" + prefix + "*\"],"
                        + "\"privileges\":[\"create_index\",\"index\",\"read\",\"maintenance\","
                        + "\"view_index_metadata\",\"delete\"]}]}");
                var response = rest.send(privileges);
                System.out.println("i0203 ES privilege probe: has_all_requested="
                        + response.path("has_all_requested").asBoolean(false));
                System.out.println("i0203 ES privilege probe response=" + response);
            } catch (RuntimeException failure) {
                System.out.println("i0203 ES privilege probe: self-check unavailable ("
                        + failure.getClass().getSimpleName() + ")");
            }
        }
    }

    private static String sha256(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
