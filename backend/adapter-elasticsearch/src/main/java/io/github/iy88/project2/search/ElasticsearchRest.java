package io.github.iy88.project2.search;

import co.elastic.clients.transport.rest5_client.low_level.Request;
import co.elastic.clients.transport.rest5_client.low_level.ResponseException;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.util.Timeout;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ElasticsearchRest implements AutoCloseable {
    private final Rest5Client client;
    private final JsonMapper json = JsonMapper.builder().build();

    public ElasticsearchRest(URI endpoint, String username, String password, int timeoutMillis) {
        validateEndpoint(endpoint);
        if (username.isBlank() || username.contains(":") || password.isBlank()) {
            throw new IllegalArgumentException("Elasticsearch requires valid Basic authentication settings");
        }
        if (timeoutMillis < 1 || timeoutMillis > 30_000) {
            throw new IllegalArgumentException("Elasticsearch timeout must be within 1–30000 ms");
        }
        Timeout timeout = Timeout.ofMilliseconds(timeoutMillis);
        String credentials = Base64.getEncoder().encodeToString((username + ":" + password)
                .getBytes(StandardCharsets.UTF_8));
        client = Rest5Client.builder(endpoint)
                .setDefaultHeaders(new BasicHeader[] {new BasicHeader("Authorization", "Basic " + credentials, true)})
                .setHttpClientConfigCallback(config -> config.disableAutomaticRetries())
                .setConnectionConfigCallback(config -> config.setConnectTimeout(timeout).setSocketTimeout(timeout))
                .setRequestConfigCallback(config -> config.setConnectionRequestTimeout(timeout)
                        .setResponseTimeout(timeout).setRedirectsEnabled(false))
                .build();
    }

    private static void validateEndpoint(URI endpoint) {
        if (!("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme())) || endpoint.getHost() == null
                || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null || !endpoint.getPath().matches("/?")) {
            throw new IllegalArgumentException("Elasticsearch endpoint must be an HTTP(S) origin");
        }
        if ("http".equals(endpoint.getScheme()) && !Set.of("127.0.0.1", "[::1]").contains(endpoint.getHost())) {
            throw new IllegalArgumentException("Elasticsearch HTTP requires a loopback IP; use HTTPS across hosts");
        }
    }

    public JsonNode send(Request request) {
        return exchange(request, false).orElseThrow();
    }

    public Optional<JsonNode> find(Request request) {
        return exchange(request, true);
    }

    private Optional<JsonNode> exchange(Request request, boolean allowMissing) {
        try {
            var response = client.performRequest(request);
            if (allowMissing && response.getStatusCode() == 404) {
                return Optional.empty();
            }
            // REST 5 can return 4xx responses without throwing ResponseException.
            if (response.getStatusCode() >= 300) {
                throw httpFailure(response.getStatusCode());
            }
            var entity = response.getEntity();
            if (entity == null) {
                throw new SearchFailure(SearchFailure.Kind.RESPONSE, "missing JSON response");
            }
            try (var input = entity.getContent()) {
                return Optional.of(json.readTree(input));
            }
        } catch (ResponseException failure) {
            if (allowMissing && failure.getResponse().getStatusCode() == 404) {
                return Optional.empty();
            }
            throw httpFailure(failure.getResponse().getStatusCode());
        } catch (IOException failure) {
            throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "transport failure");
        } catch (JacksonException failure) {
            throw new SearchFailure(SearchFailure.Kind.RESPONSE, "invalid JSON response");
        }
    }

    private static SearchFailure httpFailure(int status) {
        return new SearchFailure(switch (status) {
            case 401 -> SearchFailure.Kind.AUTHENTICATION;
            case 403 -> SearchFailure.Kind.AUTHORIZATION;
            case 502, 503, 504 -> SearchFailure.Kind.UNAVAILABLE;
            default -> SearchFailure.Kind.REQUEST;
        }, "HTTP " + status);
    }

    @Override
    public void close() throws IOException {
        client.close();
    }
}
