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
}
