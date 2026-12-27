package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.aliyun.sdk.service.oss2.OSSClient;
import io.github.iy88.project2.llm.DashScopeTextEmbeddingModel;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.oss.OssConnection;
import io.github.iy88.project2.oss.OssObjectStorage;
import io.github.iy88.project2.search.ElasticsearchProjection;
import io.github.iy88.project2.search.ElasticsearchRest;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchIndex;
import io.github.iy88.project2.search.SearchProjection;
import io.lettuce.core.RedisClient;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

// TODO(#78, #79): Remove this probe once production readiness checks cover every dependency used
// by the integrated course and material publication paths.
/** Local probe only. It prints presence and safe outcomes, never configuration values or secrets. */
class AcceptanceEnvironmentProbeTest {
    private static final List<String> REQUIRED = List.of("DATABASE_URL", "DATABASE_USERNAME",
            "DATABASE_PASSWORD", "REDIS_URL", "REDIS_NAMESPACE", "ELASTICSEARCH_URL",
            "ELASTICSEARCH_USERNAME", "ELASTICSEARCH_PASSWORD", "ELASTICSEARCH_TIMEOUT_MS",
            "ELASTICSEARCH_INDEX_PREFIX",
            "DASHSCOPE_BASE_URL", "DASHSCOPE_API_KEY", "DASHSCOPE_EMBEDDING_MODEL", "EMBEDDING_DIMENSIONS",
            "EMBEDDING_QUOTA_GROUP", "EMBEDDING_REQUESTS_PER_MINUTE", "EMBEDDING_INPUT_UNITS_PER_MINUTE",
            "EMBEDDING_MAX_IN_FLIGHT", "EMBEDDING_SEND_WINDOW_MS", "EMBEDDING_CALL_TIMEOUT_MS", "OSS_REGION", "OSS_ENDPOINT", "OSS_MATERIAL_BUCKET",
            "OSS_ACCESS_KEY_ID", "OSS_ACCESS_KEY_SECRET");

    @Test
    void verifiesTheAuthorizedDevelopmentDependencies() throws Exception {
        String path = System.getProperty("i0203.envFile");
        assumeTrue(path != null && !path.isBlank(), "Set -Di0203.envFile to the authorized dev environment file");
        var file = ApplicationEnvFile.load(new String[] {"--env-file=" + path});
        assertThat(file.mode()).isEqualTo("dev");
        var environment = new StandardEnvironment();
        file.applyTo(environment);

        var missing = REQUIRED.stream().filter(key -> {
            String value = environment.getProperty(key);
            return value == null || value.isBlank();
        }).toList();
        System.out.println("i0203 acceptance environment: APP_ENV=dev; required keys present="
                + (REQUIRED.size() - missing.size()) + "/" + REQUIRED.size()
                + (missing.isEmpty() ? "" : "; missing=" + missing));

        String databaseUrl = environment.getRequiredProperty("DATABASE_URL");
        assertThat(databaseUrl).matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|\\[::1\\]):[0-9]+/[^/?#\\s]+");
        try (var connection = DriverManager.getConnection(databaseUrl,
                environment.getRequiredProperty("DATABASE_USERNAME"),
                environment.getProperty("DATABASE_PASSWORD", ""))) {
            var result = connection.createStatement().executeQuery("select current_database()");
            result.next();
            System.out.println("i0203 PG probe: connected to dev database; loopback URL verified");
        }

        probeElasticsearch(environment);

        URI redis = URI.create(environment.getRequiredProperty("REDIS_URL"));
        assertThat(redis.getHost()).isIn("127.0.0.1", "[::1]");
        var redisClient = RedisClient.create(redis.toString());
        try (var connection = redisClient.connect()) {
            assertThat(connection.sync().ping()).isEqualTo("PONG");
            System.out.println("i0203 Redis probe: PONG on loopback development dependency");
        } finally {
            redisClient.shutdown();
        }

        String region = environment.getRequiredProperty("OSS_REGION");
        String endpoint = environment.getRequiredProperty("OSS_ENDPOINT");
        String bucket = environment.getRequiredProperty("OSS_MATERIAL_BUCKET");
        try (OSSClient client = OssConnection.open(region, endpoint,
                environment.getRequiredProperty("OSS_ACCESS_KEY_ID"),
                environment.getRequiredProperty("OSS_ACCESS_KEY_SECRET"))) {
            var storage = new OssObjectStorage(client, bucket);
            String key = "i0203-search-acceptance/probe-" + UUID.randomUUID() + ".txt";
            byte[] content = "设备无关的合成探针文本".getBytes(StandardCharsets.UTF_8);
            storage.put(key, content);
            try {
                var read = new ByteArrayOutputStream();
                storage.read(key, input -> input.transferTo(read));
                assertThat(sha256(read.toByteArray())).isEqualTo(sha256(content));
            } finally {
                storage.delete(key);
            }
            System.out.println("i0203 OSS probe: dev material bucket round-trip verified; unique prefix="
                    + key.substring(0, key.lastIndexOf('/') + 1));
        }

        String baseUrl = environment.getRequiredProperty("DASHSCOPE_BASE_URL");
        int dimensions = environment.getRequiredProperty("EMBEDDING_DIMENSIONS", Integer.class);
        var model = new DashScopeTextEmbeddingModel(baseUrl, environment.getRequiredProperty("DASHSCOPE_API_KEY"),
                environment.getRequiredProperty("EMBEDDING_CALL_TIMEOUT_MS", Integer.class));
        var embedding = model.embed(new TextEmbeddingModel.Request(List.of("传感器漂移补偿的检索探针"),
                TextEmbeddingModel.TextType.QUERY, environment.getRequiredProperty("DASHSCOPE_EMBEDDING_MODEL"),
                dimensions));
        assertThat(embedding.items()).hasSize(1);
        assertThat(embedding.items().getFirst().vector()).hasSize(dimensions);
        System.out.println("i0203 Embedding probe: native provider response verified; dimension=" + dimensions
                + "; totalTokens=" + embedding.totalTokens() + "; promptTokens=" + embedding.promptTokens());
    }

    private static void probeElasticsearch(StandardEnvironment environment)
            throws java.io.IOException {
        URI elasticsearch = URI.create(environment.getRequiredProperty("ELASTICSEARCH_URL"));
        assertThat(elasticsearch.getHost()).isIn("127.0.0.1", "[::1]");
        int vectorDimensions = environment.getRequiredProperty("EMBEDDING_DIMENSIONS", Integer.class);
        String probeIndex = null;
        try (var projection = new ElasticsearchProjection(elasticsearch,
                environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class))) {
            String prefix = environment.getRequiredProperty("ELASTICSEARCH_INDEX_PREFIX") + "i0203-probe-";
            String candidate = prefix + UUID.randomUUID().toString().replace("-", "");
            try {
                projection.ensureIndex(candidate, vectorDimensions);
                probeIndex = candidate;
            } catch (SearchFailure failure) {
                if (failure.kind() != SearchFailure.Kind.AUTHORIZATION
                        && failure.kind() != SearchFailure.Kind.REQUEST) {
                    throw failure;
                }
            }
            assertThat(probeIndex).as("an authorized dev Elasticsearch index prefix").isNotNull();
            String scope = "i0203-probe-scope";
            float[] vector = new float[vectorDimensions];
            vector[0] = 1;
            var fields = new java.util.LinkedHashMap<String, Object>();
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
            projection.write(probeIndex, List.of(new SearchIndex.Document("i0203-probe-doc", fields)));
            projection.refresh(probeIndex);
            var bm25 = projection.bm25(probeIndex, new SearchProjection.Query(Set.of("chunk"), List.of(scope),
                    "i0203-probe", "传感器", null, 1, 4));
            var knn = projection.knn(probeIndex, new SearchProjection.Query(Set.of("chunk"), List.of(scope),
                    "i0203-probe", "传感器", vector, 1, 4));
            assertThat(bm25).isNotEmpty();
            assertThat(knn).isNotEmpty();
            assertThat(projection.deleteScope(probeIndex, scope)).isEqualTo(1);
            assertThat(projection.deleteScope(probeIndex, scope)).isZero();
            System.out.println("i0203 Elasticsearch probe: authenticated and authorized; real create/write/refresh/"
                    + "BM25/kNN and idempotent scope deletion verified");
        } finally {
            if (probeIndex != null) {
                try (var rest = new ElasticsearchRest(elasticsearch,
                        environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                        environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"),
                        environment.getRequiredProperty("ELASTICSEARCH_TIMEOUT_MS", Integer.class))) {
                    rest.send(new co.elastic.clients.transport.rest5_client.low_level.Request("DELETE",
                            "/" + probeIndex));
                    System.out.println("i0203 Elasticsearch probe: temporary probe index removed");
                }
            }
        }
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
