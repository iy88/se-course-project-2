package io.github.iy88.project2;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseReceiptRecovery;
import io.github.iy88.project2.course.publication.CoursePublicationMessaging;
import io.github.iy88.project2.account.verification.MockAccountDelivery;
import io.github.iy88.project2.search.messaging.SearchMessaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.Optional;
import java.util.UUID;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@TestPropertySource("/runtime-test.properties")
@MockAccountDelivery
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ELASTICSEARCH_URL=http://127.0.0.1:1",
        "ELASTICSEARCH_USERNAME=synthetic",
        "ELASTICSEARCH_PASSWORD=synthetic",
        "ELASTICSEARCH_TIMEOUT_MS=500",
        "ELASTICSEARCH_INDEX_PREFIX=rag-chunks-gtest-",
        "DASHSCOPE_BASE_URL=https://dashscope.aliyuncs.com/api/v1",
        "DASHSCOPE_API_KEY=synthetic",
        "DASHSCOPE_EMBEDDING_MODEL=synthetic",
        "EMBEDDING_DIMENSIONS=3",
        "EMBEDDING_CALL_TIMEOUT_MS=500",
        "EMBEDDING_QUOTA_GROUP=test",
        "EMBEDDING_REQUESTS_PER_MINUTE=10",
        "EMBEDDING_INPUT_UNITS_PER_MINUTE=1000",
        "EMBEDDING_MAX_IN_FLIGHT=1",
        "DATABASE_URL=jdbc:postgresql://example.invalid/unused",
        "DATABASE_USERNAME=unused",
        "DATABASE_PASSWORD=placeholder",
        "REDIS_URL=redis://example.invalid:6379",
        "REDIS_NAMESPACE=project2:test"
})
@ActiveProfiles({"prod", "sk05-gateway-test"})
@Import(Project2ApplicationTest.GatewayWriteController.class)
class Project2ApplicationTest {
    private static final String USER_HOST = "user.example.test";
    private static final String ADMIN_HOST = "admin.example.test";

    @LocalServerPort
    int port;

    @MockitoBean
    HikariDataSource dataSource;

    @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS)
    StatefulRedisConnection<String, String> redisConnection;

    @MockitoBean(enforceOverride = true)
    SearchMessaging searchMessaging;

    @MockitoBean(enforceOverride = true)
    CoursePublicationMessaging coursePublicationMessaging;

    @MockitoBean(enforceOverride = true)
    CourseReceiptRecovery courseReceiptRecovery;

    @MockitoBean
    SessionAccess sessions;

    @BeforeEach
    void setUpSession() {
        when(sessions.resolve("session")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("session", "csrf")).thenReturn(true);
    }

    @Test
    void servesHealthWithStorageTestDoubles() throws Exception {
        stubDatabaseHealth(true);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health")).build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"status\":\"UP\"");
        }
    }
    @Test
    void reportsUnhealthyWhenTheDatabaseConnectionIsInvalid() throws Exception {
        stubDatabaseHealth(false);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health")).build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.body()).contains("\"status\":\"DOWN\"");
        }
    }

    @Test
    void acceptsEachHttpsOriginOverTheHttpUpstreamAndRejectsTheOtherSite() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            assertThat(write(client, USER_HOST, USER_HOST).statusCode()).isEqualTo(200);
            assertThat(write(client, ADMIN_HOST, ADMIN_HOST).statusCode()).isEqualTo(200);
            assertCsrfRejected(write(client, USER_HOST, ADMIN_HOST));
            assertCsrfRejected(write(client, ADMIN_HOST, USER_HOST));
        }
    }

    @Test
    void ignoresForwardedHeaderWhenItConflictsWithTheGatewayMetadata() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var spoofed = gatewayRequest(ADMIN_HOST).header("Forwarded", "proto=https;host=" + ADMIN_HOST)
                    .header("X-Forwarded-Host", USER_HOST)
                    .header("X-Forwarded-Proto", "https")
                    .header("X-Forwarded-Port", "443")
                    .build();
            assertCsrfRejected(client.send(spoofed, HttpResponse.BodyHandlers.ofString()));
            assertCsrfRejected(client.send(gatewayRequest(ADMIN_HOST).build(), HttpResponse.BodyHandlers.ofString()));
        }
    }

    private void stubDatabaseHealth(boolean valid) throws Exception {
        var connection = mock(Connection.class);
        var metadata = mock(DatabaseMetaData.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(connection.isValid(0)).thenReturn(valid);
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

    private HttpResponse<String> write(HttpClient client, String targetHost, String originHost)
            throws java.io.IOException, InterruptedException {
        var upstream = gatewayRequest(originHost).header("X-Forwarded-Host", targetHost)
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Port", "443")
                .build();
        return client.send(upstream, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder gatewayRequest(String originHost) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/skeleton/gateway-write"))
                .header("Origin", "https://" + originHost)
                .header("Cookie", SessionAccess.SESSION_COOKIE + "=session")
                .header("X-CSRF-Token", "csrf")
                .POST(HttpRequest.BodyPublishers.noBody());
    }

    private static void assertCsrfRejected(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("CSRF_INVALID");
    }

    @RestController
    static class GatewayWriteController {
        @PostMapping("/api/v1/skeleton/gateway-write")
        void write() { }
    }
}
