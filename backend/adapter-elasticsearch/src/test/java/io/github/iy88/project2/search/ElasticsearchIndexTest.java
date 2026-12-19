package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticsearchIndexTest {
    private static final String INDEX = "rag-test";
    private static final String EMPTY = """
            {"_shards":{"failed":0},"timed_out":false,"hits":{"hits":[]}}
            """;
    private static final List<String> SCOPES = List.of("current");
    private HttpServer server;
    private ElasticsearchIndex index;
    private URI origin;
    private volatile Stub response = new Stub(200, EMPTY);
    private volatile Received received;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                received = new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                        exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                Stub stub = response;
                byte[] bytes = stub.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(stub.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        index = new ElasticsearchIndex(origin, "user", "password", 2000);
    }

    @AfterEach
    void stop() throws IOException {
        server.stop(0);
        index.close();
    }

    @Test
    void createsStrictCjkAndHnswMapping() {
        respond(200, "{\"acknowledged\":true}");
        index.create(INDEX, 3);
        assertThat(received.method()).isEqualTo("PUT");
        assertThat(received.uri()).isEqualTo("/rag-test");
        assertThat(received.authorization()).isEqualTo("Basic dXNlcjpwYXNzd29yZA==");
        assertThat(received.body()).contains("\"dynamic\":\"strict\"", "\"analyzer\":\"cjk\"", "\"dims\":3",
                "\"similarity\":\"cosine\"", "\"type\":\"hnsw\"", "\"build_attempt\"", "\"chunk_digest\"");
        respond(200, "{\"acknowledged\":false}");
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.create(INDEX, 3));
    }

    @Test
    void writesNdjsonWithStableIdsAndVerifiesEveryItem() {
        var documents = List.of(new SearchIndex.Document("stable", Map.of("body", "synthetic")));
        index.write(INDEX, List.of());
        assertThat(received).isNull();

        respond(200, "{\"items\":[{\"index\":{\"status\":201}}]}");
        index.write(INDEX, documents);
        assertThat(received.uri()).isEqualTo("/rag-test/_bulk?refresh=wait_for");
        assertThat(received.body()).isEqualTo("{\"index\":{\"_id\":\"stable\"}}\n{\"body\":\"synthetic\"}\n");

        respond(200, "{\"errors\":false,\"items\":[{\"index\":{\"status\":400,\"error\":\"synthetic private data\"}}]}");
        assertFailure(SearchFailure.Kind.BULK_ITEM, () -> index.write(INDEX, documents));
        respond(200, "{\"items\":[]}");
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.write(INDEX, documents));
    }

    @Test
    void searchesChunksWithinScopeAndReturnsOnlyHitIdentityAndScore() {
        respond(200, """
                {"_shards":{"failed":0},"timed_out":false,
                "hits":{"hits":[{"_id":"doc","_score":1.25,"_source":{"chunk_id":"chunk"}}]}}
                """);
        assertThat(index.bm25(INDEX, "检索", SCOPES, 8)).containsExactly(new SearchIndex.Hit("doc", "chunk", 1.25));
        assertThat(received.uri()).isEqualTo("/rag-test/_search?allow_partial_search_results=false");
        assertThat(received.body()).contains("\"type\":\"cross_fields\"", "\"scope_key\":[\"current\"]",
                "\"document_kind\":\"chunk\"", "\"_source\":[\"chunk_id\"]");
        assertThat(index.knn(INDEX, new float[] {1, 0}, SCOPES, 8, 64)).hasSize(1);
        assertThat(received.body()).contains("\"knn\"", "\"query_vector\":[1.0,0.0]",
                "\"scope_key\":[\"current\"]", "\"num_candidates\":64");

        respond(200, EMPTY);
        assertThat(index.bm25(INDEX, "missing", SCOPES, 8)).isEmpty();
        received = null;
        assertThat(index.knn(INDEX, new float[] {1, 0}, List.of(), 8, 64)).isEmpty();
        assertThat(received).isNull();
    }

    @Test
    void classifiesHttpFailuresWithoutExposingTheResponse() {
        var expected = java.util.Map.of(401, SearchFailure.Kind.AUTHENTICATION,
                403, SearchFailure.Kind.AUTHORIZATION, 404, SearchFailure.Kind.REQUEST,
                503, SearchFailure.Kind.UNAVAILABLE);
        expected.forEach((status, kind) -> {
            respond(status, "{\"error\":\"synthetic private data\"}");
            assertFailure(kind, () -> index.bm25(INDEX, "synthetic private data", SCOPES, 8));
        });
    }

    @Test
    void distinguishesBrokenConnectionAndInvalidResponsesFromZeroHits() {
        respond(200, "invalid-json");
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.refresh(INDEX));
        respond(200, "{\"_shards\":{\"failed\":1}}");
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.refresh(INDEX));
        respond(200, "{\"_shards\":{\"failed\":0}}");
        index.refresh(INDEX);
        assertThat(received.uri()).isEqualTo("/rag-test/_refresh");
        respond(200, EMPTY.replace("false", "true"));
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.bm25(INDEX, "timeout", SCOPES, 8));
        respond(200, EMPTY.replace("[]", "[{}]"));
        assertFailure(SearchFailure.Kind.RESPONSE, () -> index.bm25(INDEX, "malformed", SCOPES, 8));
        server.stop(0);
        assertFailure(SearchFailure.Kind.UNAVAILABLE, () -> index.refresh(INDEX));
    }

    @Test
    void rejectsUnsafeConfigurationAndIndexNames() {
        assertThatThrownBy(() -> new ElasticsearchIndex(URI.create("http://user:secret@localhost"), "a", "b", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("secret");
        assertThatThrownBy(() -> new ElasticsearchIndex(origin, "a:b", "b", 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ElasticsearchIndex(origin, "a", "b", 30_001))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> index.create("rag-*", 3)).isInstanceOf(IllegalArgumentException.class);
        assertThat(received).isNull();
    }

    @Test
    void acceptsOnlyLiteralLoopbackOriginsOverHttp() throws IOException {
        assertThatThrownBy(() -> new ElasticsearchRest(URI.create("http://search.internal:9200"), "a", "b", 1000))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("use HTTPS across hosts");
        try (var ipv6 = new ElasticsearchRest(URI.create("http://[::1]:9200"), "a", "b", 1000);
                var remote = new ElasticsearchRest(URI.create("https://search.internal:9200"), "a", "b", 1000)) {
            assertThat(ipv6).isNotNull();
            assertThat(remote).isNotNull();
        }
    }

    private void respond(int status, String body) {
        response = new Stub(status, body);
    }

    private static void assertFailure(SearchFailure.Kind kind, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(SearchFailure.class, failure -> {
            assertThat(failure.kind()).isEqualTo(kind);
            assertThat(failure).hasNoCause().hasMessageNotContaining("synthetic private data");
        });
    }

    private record Stub(int status, String body) {
    }

    private record Received(String method, String uri, String authorization, String body) {
    }
}
