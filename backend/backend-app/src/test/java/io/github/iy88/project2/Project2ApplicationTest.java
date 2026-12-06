package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ELASTICSEARCH_URL=http://127.0.0.1:1",
        "ELASTICSEARCH_USERNAME=synthetic",
        "ELASTICSEARCH_PASSWORD=synthetic",
        "ELASTICSEARCH_TIMEOUT_MS=500",
        "DATABASE_URL=jdbc:postgresql://example.invalid/unused",
        "DATABASE_USERNAME=unused",
        "DATABASE_PASSWORD=placeholder",
        "REDIS_URL=redis://example.invalid:6379",
        "REDIS_NAMESPACE=project2:test"
})
class Project2ApplicationTest {
    @LocalServerPort
    int port;

    @MockitoBean
    HikariDataSource dataSource;

    @MockitoBean
    StatefulRedisConnection<String, String> redisConnection;

    @Test
    void servesHealthWithStorageTestDoubles() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health")).build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"status\":\"UP\"");
        }
    }
    @Test
    void servesTheOpenApiDocumentAndKeepsExampleRoutesTestOnly() throws Exception {
        String address = "http://127.0.0.1:" + port;
        try (var client = HttpClient.newHttpClient()) {
            var spec = HttpRequest.newBuilder(URI.create(address + "/openapi.json")).build();
            var doc = client.send(spec, HttpResponse.BodyHandlers.ofString());
            assertThat(doc.statusCode()).isEqualTo(200);
            assertThat(doc.body()).contains("\"openapi\": \"3.1.0\"").doesNotContain("/skeleton/examples");

            var sample = HttpRequest.newBuilder(URI.create(address + "/api/v1/skeleton/examples")).build();
            var missing = client.send(sample, HttpResponse.BodyHandlers.ofString());
            assertThat(missing.statusCode()).isEqualTo(404);
            assertThat(missing.body()).contains("NOT_FOUND", "traceId",
                    missing.headers().firstValue("X-Request-Id").orElseThrow());
        }
    }
}
