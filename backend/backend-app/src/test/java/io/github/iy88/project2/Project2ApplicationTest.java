package io.github.iy88.project2;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import com.zaxxer.hikari.HikariDataSource;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

@TestPropertySource("/runtime-test.properties")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ELASTICSEARCH_URL=http://127.0.0.1:1",
        "ELASTICSEARCH_USERNAME=synthetic",
        "ELASTICSEARCH_PASSWORD=synthetic",
        "ELASTICSEARCH_TIMEOUT_MS=500",
        "ELASTICSEARCH_INDEX_PREFIX=rag-chunks-gtest-",
        "DASHSCOPE_BASE_URL=https://dashscope.aliyuncs.com/api/v1",
        "DASHSCOPE_API_KEY=synthetic",
        "DASHSCOPE_EMBEDDING_MODEL=synthetic",
        "DASHSCOPE_GENERAL_MODEL=qwen3.8-flash",
        "DASHSCOPE_RERANKER_MODEL=rerank-test",
        "LLM_CONTEXT_LIMIT_TOKENS=32000",
        "LLM_INPUT_LIMIT_TOKENS=24000",
        "LLM_MAX_OUTPUT_TOKENS=4000",
        "LLM_VERIFIED_IMAGE_TOKEN_BOUND=2562",
        "APP_LLM_QUOTA_PRICING_VERSION=price-test",
        "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT=150",
        "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT=30",
        "APP_LLM_QUOTA_EMBEDDING_INPUT_CREDITS_PER_MILLION_TOKENS=15.625",
        "APP_LLM_QUOTA_RERANKER_INPUT_CREDITS_PER_MILLION_TOKENS=62.5",
        "APP_LLM_QUOTA_GENERAL_INPUT_CREDITS_PER_MILLION_TOKENS=100",
        "APP_LLM_QUOTA_GENERAL_OUTPUT_CREDITS_PER_MILLION_TOKENS=337.5",
        "APP_LLM_QUOTA_GENERAL_CACHE_HIT_CREDITS_PER_MILLION_TOKENS=12.5",
        "LLM_THINKING_INPUT_LIMIT_TOKENS=24000",
        "QA_PLAN_MAX_SUBQUERIES=4",
        "QA_PLAN_MAX_INPUT_TOKENS=2048",
        "QA_PLAN_MAX_OUTPUT_TOKENS=256",
        "QA_PLAN_TIMEOUT_MS=15000",
        "QA_RERANK_MIN_SCORE=0.60",
        "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED=false",
        "QA_HISTORY_VECTOR_WEIGHT=0.0",
        "EMBEDDING_DIMENSIONS=3",
        "EMBEDDING_CALL_TIMEOUT_MS=500", "EMBEDDING_SEND_WINDOW_MS=5000",
        "EMBEDDING_QUOTA_GROUP=test",
        "EMBEDDING_REQUESTS_PER_MINUTE=10",
        "EMBEDDING_INPUT_UNITS_PER_MINUTE=1000",
        "EMBEDDING_MAX_IN_FLIGHT=1",
        "DATABASE_URL=jdbc:postgresql://example.invalid/unused",
        "DATABASE_USERNAME=unused",
        "DATABASE_PASSWORD=placeholder",
        "REDIS_URL=redis://example.invalid:6379",
        "QA_MQ_SHARD_COUNT=1",
        "API_DATABASE_POOL_MAX_SIZE=16",
        "DATABASE_POOL_MIN_IDLE=2",
        "DATABASE_POOL_CONNECTION_TIMEOUT_MS=10000",
        "DATABASE_POOL_MAX_LIFETIME_MS=1800000",
        "DATABASE_POOL_LEAK_DETECTION_THRESHOLD_MS=0",
        "QA_SSE_MAX_CONCURRENT_READS=2",
        "QA_STREAM_BATCH_MAX_MS=100",
        "QA_STREAM_BATCH_MAX_BYTES=8192",
        "QA_STREAM_BATCH_MAX_ITEMS=32",
        "QA_SSE_HEARTBEAT_SECONDS=15",
        "QA_SSE_MAX_PENDING_BYTES=524288",
        "QA_SSE_CATCHUP_LIMIT=100",
        "REDIS_NAMESPACE=project2:test"
})
@ActiveProfiles({"prod", "sk05-gateway-test"})
@Import(Project2ApplicationTest.GatewayWriteController.class)
class Project2ApplicationTest {
    private static final String API_BASE = "/api/v1";
    private static final String USER_HOST = "user.example.test";
    private static final String ADMIN_HOST = "admin.example.test";

    @LocalServerPort
    int port;

    @MockitoBean
    HikariDataSource dataSource;

    @MockitoBean(name = "llmQuotaPolicyBootstrap")
    ApplicationRunner quotaBootstrap;

    @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS)
    StatefulRedisConnection<String, String> redisConnection;

    @MockitoBean
    RedisAdmissionContinuity.Bootstrap admissionBootstrap;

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
    void servesTheOpenApiDocumentAndKeepsExampleRoutesTestOnly(
            @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings) throws Exception {
        String address = "http://127.0.0.1:" + port;
        try (var client = HttpClient.newHttpClient()) {
            var spec = HttpRequest.newBuilder(URI.create(address + "/openapi.json")).build();
            var doc = client.send(spec, HttpResponse.BodyHandlers.ofString());
            assertThat(doc.statusCode()).isEqualTo(200);
            assertThat(doc.body()).contains("\"openapi\": \"3.1.0\"").doesNotContain("/skeleton/examples");
            assertRouteParity(openApiRoutes(doc.body()), springRoutes(mappings));

            var sample = HttpRequest.newBuilder(URI.create(address + "/api/v1/skeleton/examples")).build();
            var missing = client.send(sample, HttpResponse.BodyHandlers.ofString());
            assertThat(missing.statusCode()).isEqualTo(404);
            assertThat(missing.body()).contains("NOT_FOUND", "traceId",
                    missing.headers().firstValue("X-Request-Id").orElseThrow());
        }
    }

    @Test
    void studentCannotReachMaintenanceRedrive(
            @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings) throws Exception {
        when(sessions.resolve("student")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.STUDENT)));
        when(sessions.matchesSessionCsrf("student", "csrf")).thenReturn(true);
        assertThat(springRoutes(mappings)).noneMatch(route -> route.contains("/redrive"));
        String address = "http://127.0.0.1:" + port + "/api/v1/internal/tasks/redrive";
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(address))
                    .header("Cookie", SessionAccess.SESSION_COOKIE + "=student")
                    .header("X-CSRF-Token", "csrf")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"taskKind\":\"SEARCH_INDEX_CLEANUP\"}")).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(404);
        }
    }

    private static void assertRouteParity(Set<String> documented, Set<String> registered) {
        var missing = new TreeSet<>(documented);
        missing.removeAll(registered);
        var undocumented = new TreeSet<>(registered);
        undocumented.removeAll(documented);
        assertThat(registered).withFailMessage("Missing in Spring: %s%nMissing in OpenAPI: %s", missing, undocumented)
                .isEqualTo(documented);
    }

    private static Set<String> openApiRoutes(String document) {
        var spec = JsonMapper.builder().build().readTree(document);
        String base = spec.at("/servers/0/url").asString();
        assertThat(base).isEqualTo(API_BASE);
        Set<String> routes = new TreeSet<>();
        var paths = spec.path("paths");
        for (String path : paths.propertyNames()) {
            for (RequestMethod method : RequestMethod.values()) {
                var operation = paths.path(path).path(method.name().toLowerCase(Locale.ROOT));
                if (!operation.isMissingNode()) {
                    String route = method + " " + base + path;
                    assertThat(operation.path("x-implementation-status").asString("")).as(route).isEqualTo("implemented");
                    routes.add(route);
                }
            }
        }
        return routes;
    }

    private static Set<String> springRoutes(RequestMappingHandlerMapping mappings) {
        Set<String> routes = new TreeSet<>();
        mappings.getHandlerMethods().forEach((mapping, handler) -> {
            if (handler.getBeanType() == GatewayWriteController.class) {
                return;
            }
            for (String path : mapping.getPatternValues()) {
                if (path.equals(API_BASE) || path.startsWith(API_BASE + "/")) {
                    var methods = mapping.getMethodsCondition().getMethods();
                    assertThat(methods).as("Explicit HTTP methods for %s", path).isNotEmpty();
                    methods.forEach(method -> routes.add(method + " " + path));
                }
            }
        });
        return routes;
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
