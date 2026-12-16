package io.github.iy88.project2.http;

import org.springframework.test.context.TestPropertySource;

import io.github.iy88.project2.account.verification.MockAccountDelivery;
import io.github.iy88.project2.MockCoursePublication;
import io.github.iy88.project2.search.messaging.SearchMessaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Optional;
import java.util.UUID;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.mockito.Answers;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@TestPropertySource("/runtime-test.properties")
@MockAccountDelivery
@MockCoursePublication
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
@Import(GatewayOriginTest.WriteController.class)
class GatewayOriginTest {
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

    @MockitoBean
    SessionAccess sessions;

    @BeforeEach
    void setUp() {
        when(sessions.resolve("session")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("session", "csrf")).thenReturn(true);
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
            var spoofed = request(ADMIN_HOST).header("Forwarded", "proto=https;host=" + ADMIN_HOST)
                    .header("X-Forwarded-Host", USER_HOST)
                    .header("X-Forwarded-Proto", "https")
                    .header("X-Forwarded-Port", "443")
                    .build();
            assertCsrfRejected(client.send(spoofed, HttpResponse.BodyHandlers.ofString()));
            assertCsrfRejected(client.send(request(ADMIN_HOST).build(), HttpResponse.BodyHandlers.ofString()));
        }
    }

    private HttpResponse<String> write(HttpClient client, String targetHost, String originHost)
            throws IOException, InterruptedException {
        var upstream = request(originHost).header("X-Forwarded-Host", targetHost)
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Port", "443")
                .build();
        return client.send(upstream, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String originHost) {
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
    @Profile("sk05-gateway-test")
    static class WriteController {
        @PostMapping("/api/v1/skeleton/gateway-write")
        void write() { }
    }
}
