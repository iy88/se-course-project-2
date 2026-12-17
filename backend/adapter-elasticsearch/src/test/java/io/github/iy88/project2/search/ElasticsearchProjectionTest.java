package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticsearchProjectionTest {
    private static final String INDEX = "rag-chunks-gtest";
    private HttpServer server;
    private ElasticsearchProjection projection;
    private final ConcurrentLinkedQueue<Stub> responses = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Received> requests = new ConcurrentLinkedQueue<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                requests.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(), body));
                Stub stub = responses.poll();
                if (stub == null) {
                    stub = new Stub(500, "{\"error\":\"unexpected\"}");
                }
                byte[] bytes = stub.body().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(stub.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        projection = new ElasticsearchProjection(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                "user", "password", 2000);
    }

    @AfterEach
    void stop() throws IOException {
        projection.close();
        server.stop(0);
    }

    @Test
    void refusesUnauthorizedMappingReadsWithoutFallback() {
        respond(403, "{}");
        assertThatThrownBy(() -> projection.ensureIndex(INDEX, 4))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.AUTHORIZATION));
        respond(404, "{\"error\":\"missing\"}");
        assertThat(projection.exists(INDEX)).isFalse();
        respond(403, "{}");
        assertThatThrownBy(() -> projection.exists(INDEX))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.AUTHORIZATION));
        assertThat(requests).hasSize(3);
    }

    @Test
    void verifiesEveryDocumentDigestInTheExactScope() throws Exception {
        String digest = digest("chunk:docdigest");
        respond(200, "{\"count\":2,\"_shards\":{\"failed\":0}}");
        respond(200, "{\"_shards\":{\"failed\":0},\"timed_out\":false,\"hits\":{\"total\":{\"value\":1},"
                + "\"hits\":[{\"_source\":{\"chunk_count\":1,\"chunk_digest\":\"" + digest + "\"}}]}}");
        respond(200, "{\"_shards\":{\"failed\":0},\"timed_out\":false,\"hits\":{\"total\":{\"value\":1},"
                + "\"hits\":[{\"_source\":{\"chunk_id\":\"chunk\",\"document_digest\":\"docdigest\"}}]}}");
        var manifest = projection.verify(INDEX, "scope");
        assertThat(manifest.chunkCount()).isEqualTo(1);
        assertThat(manifest.documentCount()).isEqualTo(1);
        assertThat(requests).anySatisfy(request -> assertThat(request.body()).contains("document_digest"));
    }

    @Test
    void rejectsAScopeWithTheSameCountButAnotherDocumentDigest() {
        respond(200, "{\"count\":2,\"_shards\":{\"failed\":0}}");
        respond(200, "{\"_shards\":{\"failed\":0},\"timed_out\":false,\"hits\":{\"total\":{\"value\":1},"
                + "\"hits\":[{\"_source\":{\"chunk_count\":1,\"chunk_digest\":\"wrong\"}}]}}");
        respond(200, "{\"_shards\":{\"failed\":0},\"timed_out\":false,\"hits\":{\"total\":{\"value\":1},"
                + "\"hits\":[{\"_source\":{\"chunk_id\":\"chunk\",\"document_digest\":\"docdigest\"}}]}}");
        assertThatThrownBy(() -> projection.verify(INDEX, "scope"))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.RESPONSE));
    }

    @Test
    void rejectsPartialShardsAndTimedOutSearch() {
        respond(200, "{\"count\":2,\"_shards\":{\"failed\":1}}");
        assertThatThrownBy(() -> projection.verify(INDEX, "scope"))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.RESPONSE));

        respond(200, "{\"count\":2,\"_shards\":{\"failed\":0}}");
        respond(200, "{\"_shards\":{\"failed\":0},\"timed_out\":true,\"hits\":{\"hits\":[]}}");
        assertThatThrownBy(() -> projection.verify(INDEX, "scope"))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.RESPONSE));
    }

    @Test
    void writesDocumentsAndChecksEachBulkItem() {
        respond(200, "{\"errors\":false,\"items\":[{\"index\":{\"status\":201}}]}");
        projection.write(INDEX, List.of(new SearchIndex.Document("doc", Map.of("body", "synthetic"))));
        assertThat(requests.poll().body()).contains("\"_id\":\"doc\"");

        respond(200, "{\"errors\":false,\"items\":[{\"index\":{\"status\":400,\"error\":\"private\"}}]}");
        assertThatThrownBy(() -> projection.write(INDEX, List.of(
                new SearchIndex.Document("doc", Map.of("body", "synthetic")))))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.BULK_ITEM));
    }

    @Test
    void buildsBm25AndKnnWithTheSameScopeAndDocumentFilters() {
        String empty = "{\"_shards\":{\"failed\":0},\"timed_out\":false,\"hits\":{\"hits\":[]}}";
        respond(200, empty);
        projection.bm25(INDEX, query());
        assertThat(requests.poll().body()).contains("\"scope_key\":[\"scope\"]", "\"document_kind\":[\"MATERIAL\"]",
                "\"cross_fields\"");
        respond(200, empty);
        projection.knn(INDEX, query());
        assertThat(requests.poll().body()).contains("\"query_vector\":[1.0,0.0]", "\"num_candidates\":64");
    }

    @Test
    void createsTheMappedIndexOnlyWhenMissing() {
        respond(404, "{\"error\":\"missing\"}");
        respond(200, "{\"acknowledged\":true}");
        projection.ensureIndex(INDEX, 3);
        assertThat(requests.poll().method()).isEqualTo("GET");
        var create = requests.poll();
        assertThat(create.method()).isEqualTo("PUT");
        assertThat(create.body()).contains("\"document_digest\"", "\"dims\":3", "\"dynamic\":\"strict\"");

        respond(200, "{\"" + INDEX + "\":{\"mappings\":{\"properties\":{\"embedding\":{\"dims\":3}}}}}");
        projection.ensureIndex(INDEX, 3);
        respond(200, "{\"" + INDEX + "\":{\"mappings\":{\"properties\":{\"embedding\":{\"dims\":4}}}}}");
        assertThatThrownBy(() -> projection.ensureIndex(INDEX, 3))
                .isInstanceOf(SearchFailure.class);
    }

    @Test
    void deletesOneExactScopeAndRejectsFailedDeletion() {
        respond(200, "{\"deleted\":2,\"failures\":[]}");
        assertThat(projection.deleteScope(INDEX, "scope")).isEqualTo(2);
        respond(200, "{\"deleted\":0,\"failures\":[{\"cause\":\"private\"}]}");
        assertThatThrownBy(() -> projection.deleteScope(INDEX, "scope"))
                .isInstanceOfSatisfying(SearchFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(SearchFailure.Kind.RESPONSE));
    }

    private static SearchProjection.Query query() {
        return new SearchProjection.Query(Set.of("MATERIAL"), List.of("scope"), "gtest", "查询",
                new float[] {1, 0}, 8, 64);
    }

    private void respond(int status, String body) {
        responses.add(new Stub(status, body));
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private record Stub(int status, String body) { }

    private record Received(String method, String uri, String body) { }
}
