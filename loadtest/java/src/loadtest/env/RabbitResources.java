package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.maintenance.messaging.MessagingProbe;
import io.github.iy88.project2.maintenance.messaging.RabbitMqProvisioner;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class RabbitResources {
    static final String COMPONENT = "RabbitMQ";
    private final MessagingSettings settings;
    private final HttpClient client;
    private final String authorization;
    private final List<String> paths;
    private final JsonMapper json = JsonMapper.builder().build();

    RabbitResources(Properties runtime, Properties admin) {
        this(new MessagingSettings(RunConfiguration.required(runtime, "RABBITMQ_HOST"),
                Integer.parseInt(RunConfiguration.required(runtime, "RABBITMQ_PORT")),
                RunConfiguration.required(runtime, "RABBITMQ_VHOST"),
                URI.create(RunConfiguration.required(runtime, "RABBITMQ_MANAGEMENT_URL")),
                RunConfiguration.required(admin, "RABBITMQ_ADMIN_USERNAME"),
                RunConfiguration.required(admin, "RABBITMQ_ADMIN_PASSWORD"),
                RunConfiguration.required(runtime, "RABBITMQ_PUBLISHER_USERNAME"),
                RunConfiguration.required(runtime, "RABBITMQ_PUBLISHER_PASSWORD"),
                RunConfiguration.required(runtime, "RABBITMQ_CONSUMER_USERNAME"),
                RunConfiguration.required(runtime, "RABBITMQ_CONSUMER_PASSWORD"),
                Integer.parseInt(RunConfiguration.required(runtime, "QA_MQ_SHARD_COUNT"))));
    }

    private RabbitResources(MessagingSettings settings) {
        this.settings = settings;
        require(!settings.adminUsername().contains(":") && !settings.adminUsername().equals(settings.publisherUsername())
                && !settings.adminUsername().equals(settings.consumerUsername()), "RabbitMQ administrator must differ from run accounts");
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).proxy(java.net.ProxySelector.of(null)).build();
        byte[] credentials = (settings.adminUsername() + ":" + settings.adminPassword()).getBytes(StandardCharsets.UTF_8);
        authorization = "Basic " + Base64.getEncoder().encodeToString(credentials);
        paths = List.of("/api/vhosts/" + encode(settings.vhost()), "/api/users/" + encode(settings.publisherUsername()),
                "/api/users/" + encode(settings.consumerUsername()));
    }

    String preflight() throws IOException, InterruptedException {
        var tags = get("/api/whoami").orElseThrow().path("tags");
        require(tags.isArray() && tags.valueStream().anyMatch(tag -> "administrator".equals(tag.asText())),
                "RabbitMQ load testing requires a management administrator");
        require("ok".equals(get("/api/health/checks/port-listener/" + settings.port()).orElseThrow().path("status").asText()),
                "RabbitMQ management cannot see the configured AMQP listener");
        requireAbsent();
        return identity();
    }

    void initialize(String expected, Ownership ownership) throws Exception {
        require(expected.equals(preflight()), "RabbitMQ cluster changed before initialization");
        ownership.record(COMPONENT, expected);
        new RabbitMqProvisioner(settings).provision();
        MessagingProbe.verify(settings);
    }

    void cleanup(Ownership ownership) throws Exception {
        require(ownership.identity(COMPONENT).equals(identity()), "RabbitMQ cluster differs from the owned cluster");
        var connections = get("/api/vhosts/" + encode(settings.vhost()) + "/connections");
        if (connections.isPresent()) {
            require(connections.get().isArray() && connections.get().isEmpty(),
                    "Stop RabbitMQ connections to the run vhost before cleanup");
        }
        for (String account : List.of(settings.publisherUsername(), settings.consumerUsername())) {
            if (get("/api/users/" + encode(account)).isPresent()) {
                var permissions = get("/api/users/" + encode(account) + "/permissions").orElseThrow();
                require(permissions.isArray() && permissions.valueStream().allMatch(row ->
                        settings.vhost().equals(row.path("vhost").asText())),
                        "RabbitMQ run user has permissions outside the owned vhost");
            }
        }
        for (String path : paths) {
            var response = exchange("DELETE", path);
            require(response.statusCode() == 404 || (response.statusCode() >= 200 && response.statusCode() < 300),
                    "RabbitMQ cleanup HTTP " + response.statusCode());
        }
        requireAbsent();
    }

    private void requireAbsent() throws IOException, InterruptedException {
        for (String path : paths) {
            require(get(path).isEmpty(), "RabbitMQ run vhost or users already exist");
        }
    }

    private String identity() throws IOException, InterruptedException {
        var overview = get("/api/overview").orElseThrow();
        String name = overview.path("cluster_name").asText();
        String node = overview.path("node").asText();
        require(!name.isBlank() && !node.isBlank(), "RabbitMQ cluster identifier unavailable");
        return name + "/" + node;
    }

    private Optional<JsonNode> get(String path) throws IOException, InterruptedException {
        var response = exchange("GET", path);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        require(response.statusCode() == 200, "RabbitMQ request HTTP " + response.statusCode());
        return Optional.of(json.readTree(response.body()));
    }

    private HttpResponse<String> exchange(String method, String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(settings.managementUrl().resolve(path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", authorization)
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
