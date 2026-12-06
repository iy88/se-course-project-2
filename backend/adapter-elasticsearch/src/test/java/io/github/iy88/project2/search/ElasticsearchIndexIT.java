package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.jupiter.api.Test;

class ElasticsearchIndexIT {
    @Test
    void verifiesAuthenticatedProjectionOnLocalSingleNode() throws IOException {
        String url = System.getenv("SK07_ES_TEST_URL");
        assumeTrue(url != null, "Set SK07_ES_TEST_URL to enable the local Elasticsearch probe");
        URI origin = URI.create(url);
        assertThat(origin.getHost()).isIn("127.0.0.1", "localhost");
        String username = required("SK07_ES_TEST_USERNAME");
        String password = required("SK07_ES_TEST_PASSWORD");
        String index = "project2-sk07-it-" + UUID.randomUUID();

        try (var search = new ElasticsearchIndex(origin, username, password, 5000);
                var rejected = new ElasticsearchIndex(origin, username, UUID.randomUUID().toString(), 5000)) {
            assertThatThrownBy(() -> rejected.refresh(index)).isInstanceOfSatisfying(SearchFailure.class,
                    failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.AUTHENTICATION));
            try {
                search.create(index, 3);
                var documents = List.of(
                        chunk("doc-alpha", "alpha", "active", "课程 向量 检索", new float[] {1, 0, 0}),
                        chunk("doc-beta", "beta", "active", "期末 复习 指南", new float[] {0, 1, 0}),
                        chunk("doc-private", "other", "other", "课程 向量 检索", new float[] {1, 0, 0}),
                        new SearchIndex.Document("manifest", Map.of("document_kind", "manifest",
                                "scope_key", "active", "chunk_count", 2, "chunk_digest", "synthetic")));
                search.write(index, documents);
                search.write(index, documents);
                search.refresh(index);
                var scopes = List.of("active");
                assertThat(search.bm25(index, "向量检索", scopes, 8)).extracting(SearchIndex.Hit::chunkId)
                        .containsExactly("alpha");
                assertThat(search.knn(index, new float[] {1, 0, 0}, scopes, 2, 16))
                        .extracting(SearchIndex.Hit::chunkId).containsExactly("alpha", "beta");
                assertThat(search.bm25(index, "不存在的词汇", scopes, 8)).isEmpty();
                assertThat(search.knn(index, new float[] {1, 0, 0}, List.of("unpublished"), 2, 16)).isEmpty();
            } finally {
                removeIndex(origin, username, password, index);
            }
        }
    }

    private static SearchIndex.Document chunk(String id, String chunkId, String scope, String body, float[] vector) {
        return new SearchIndex.Document(id, Map.of("document_kind", "chunk", "chunk_id", chunkId,
                "scope_key", scope, "body", body, "embedding", vector));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + name);
        }
        return value;
    }

    private static void removeIndex(URI origin, String username, String password, String index) throws IOException {
        String auth = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        try (var client = Rest5Client.builder(origin)
                .setDefaultHeaders(new BasicHeader[] {new BasicHeader("Authorization", "Basic " + auth)}).build()) {
            assertThat(client.performRequest(new Request("DELETE", "/" + index)).getStatusCode()).isIn(200, 404);
            assertThat(client.performRequest(new Request("GET", "/" + index)).getStatusCode()).isEqualTo(404);
        }
    }
}
