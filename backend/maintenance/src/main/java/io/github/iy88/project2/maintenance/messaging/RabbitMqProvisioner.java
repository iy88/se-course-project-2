package io.github.iy88.project2.maintenance.messaging;

import io.github.iy88.project2.account.kernel.IdentityChangeContract;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.impl.NetworkConnection;

public final class RabbitMqProvisioner {

    private static final String ALLOWED_EXCHANGES = "^(project2\\.task|project2\\.event|project2\\.dead)$";
    private static final String ALLOWED_QUEUES = "^project2\\.(task|event|dead)\\..+$";
    private static final String NONE = "^$";

    @FunctionalInterface
    interface RequestSender {
        Response send(String method, URI uri, String authorization, String body)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface ResetWitness {
        Connection open(MessagingSettings settings, String name) throws IOException;
    }

    record Response(int status, String body) {

        Response(int status) {
            this(status, "");
        }
    }

    private final MessagingSettings settings;
    private final RequestSender sender;
    private final ResetWitness witness;

    public RabbitMqProvisioner(MessagingSettings settings) {
        this(settings, RabbitMqProvisioner::send);
    }

    RabbitMqProvisioner(MessagingSettings settings, RequestSender sender) {
        this(settings, sender, MessagingProbe::openResetWitness);
    }

    RabbitMqProvisioner(MessagingSettings settings, RequestSender sender, ResetWitness witness) {
        this.settings = settings;
        this.sender = sender;
        this.witness = witness;
    }

    public void provision() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        boolean publisherExists = dedicatedUserExists(base, settings.publisherUsername());
        boolean consumerExists = dedicatedUserExists(base, settings.consumerUsername());
        if (!publisherExists) {
            putUser(settings.publisherUsername(), settings.publisherPassword());
        }
        if (!consumerExists) {
            putUser(settings.consumerUsername(), settings.consumerPassword());
        }
        provisionTopology();
    }

    private void provisionTopology() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        put(base.resolve("api/vhosts/" + encodePath(settings.vhost())), "{}");
        putExchange("project2.task", "direct");
        putExchange("project2.event", "topic");
        putExchange("project2.dead", "direct");
        putQueue("project2.dead.quarantine");
        putQueue("project2.task.account.email-verification");
        bindQueue("project2.task", "project2.task.account.email-verification", "account.email-verification");
        putQueue("project2.task.material.extract");
        bindQueue("project2.task", "project2.task.material.extract", "material.extract");
        putQueue("project2.task.runtime.recover");
        bindQueue("project2.task", "project2.task.runtime.recover", "runtime.recover");
        putQueue("project2.task.statistics.material-open");
        bindQueue("project2.task", "project2.task.statistics.material-open", "statistics.material-open");
        putQueue("project2.task.material.cleanup");
        bindQueue("project2.task", "project2.task.material.cleanup", "material.cleanup");
        putQueue("project2.task.qa.attachment.cleanup");
        bindQueue("project2.task", "project2.task.qa.attachment.cleanup", "qa.attachment.cleanup");
        putQueue("project2.task.course.search");
        bindQueue("project2.task", "project2.task.course.search", "course.search");
        putQueue("project2.task.qa.index.write");
        bindQueue("project2.task", "project2.task.qa.index.write", "qa.index.write");
        putQueue("project2.task.qa.index.cleanup");
        bindQueue("project2.task", "project2.task.qa.index.cleanup", "qa.index.cleanup");
        putQueue("project2.task.account.avatar-cleanup");
        bindQueue("project2.task", "project2.task.account.avatar-cleanup", "account.avatar-cleanup");
        putQueue("project2.task.notification.inbox");
        bindQueue("project2.task", "project2.task.notification.inbox", "notification.inbox");
        for (IdentityChangeContract.Consumer consumer : IdentityChangeContract.CONSUMERS) {
            putQueue(consumer.queue());
            bindQueue("project2.event", consumer.queue(), consumer.routingKey());
        }
        QaGenerationTopology qaTopology = new QaGenerationTopology(settings.qaShardCount());
        for (QaGenerationTopology.Binding binding : qaTopology.taskBindings()) {
            putQueue(binding.queue());
            bindQueue(binding.exchange(), binding.queue(), binding.routingKey());
        }
        for (QaGenerationTopology.Binding binding : qaTopology.eventBindings()) {
            putQueue(binding.queue());
            bindQueue(binding.exchange(), binding.queue(), binding.routingKey());
        }
        provisionSemanticTopology();
        putPermissions(settings.publisherUsername(), NONE, ALLOWED_EXCHANGES, NONE);
        putPermissions(settings.consumerUsername(), NONE, NONE, ALLOWED_QUEUES);
    }

    private void provisionSemanticTopology() throws IOException, InterruptedException {
        // Recovery fencing and transient store failures may require unbounded broker redelivery.
        String workArguments = ",\"x-single-active-consumer\":true,\"x-delivery-limit\":-1";
        putQueue(SemanticTopology.EVENT_QUEUE, workArguments);
        for (String route : SemanticTopology.EVENTS) {
            bindQueue(SemanticTopology.EVENT_EXCHANGE, SemanticTopology.EVENT_QUEUE, route);
        }
        for (int shard = 0; shard < SemanticTopology.SHARDS; shard++) {
            String queue = SemanticTopology.taskQueue(shard);
            putQueue(queue, workArguments);
            for (String task : SemanticTopology.TASKS) {
                bindQueue(SemanticTopology.TASK_EXCHANGE, queue, SemanticTopology.taskKey(task, shard));
            }
        }
        putQueue(SemanticTopology.DEAD_QUEUE);
        bindQueue(SemanticTopology.DEAD_EXCHANGE, SemanticTopology.DEAD_QUEUE, SemanticTopology.DEAD_ROUTE);
    }

    public void checkResetTarget() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        JsonNode tags = read(base.resolve("api/whoami")).path("tags");
        if (!tags.isArray()
                || StreamSupport.stream(tags.spliterator(), false).noneMatch(tag -> "administrator".equals(tag.asText()))) {
            throw new IllegalStateException("RabbitMQ reset requires a management administrator");
        }
        read(base.resolve("api/health/checks/port-listener/" + settings.port()));
        requireStopped(readArray(base.resolve("api/connections")));
        for (String username : List.of(settings.publisherUsername(), settings.consumerUsername())) {
            if (!dedicatedUserExists(base, username)) {
                throw new IllegalStateException("RabbitMQ runtime accounts must exist before reset; run mq init");
            }
        }
        requireSameDeployment(base);
    }

    private void requireSameDeployment(URI base) throws IOException, InterruptedException {
        String nonce = "project2-reset-" + UUID.randomUUID();
        URI connections = userConnections(base, settings.adminUsername());
        // Use the default vhost so retrying still works after the target vhost or its accounts were deleted.
        try (Connection probe = witness.open(settings, nonce)) {
            for (int attempt = 0; attempt < 12 && probe.isOpen(); attempt++) {
                for (JsonNode connection : readArray(connections)) {
                    if ("/".equals(connection.path("vhost").asText())
                            && settings.adminUsername().equals(connection.path("user").asText())
                            && matchesWitness(connection, probe, nonce)) {
                        verifyStoppedDeployment(base, probe, nonce);
                        return;
                    }
                }
                Thread.sleep(500);
            }
        }
        throw new IllegalStateException("RabbitMQ Management API cannot see the AMQP reset witness");
    }

    private void verifyStoppedDeployment(URI base, Connection probe, String nonce)
            throws IOException, InterruptedException {
        var allConnections = readArray(base.resolve("api/connections"));
        requireStopped(allConnections);
        if (StreamSupport.stream(allConnections.spliterator(), false)
                .noneMatch(value -> matchesWitness(value, probe, nonce))) {
            // Without management metrics the global list can be empty even while AMQP is connected.
            for (JsonNode user : readArray(base.resolve("api/users"))) {
                String username = user.path("name").asText();
                if (username.isBlank()) {
                    throw new IllegalStateException("RabbitMQ returned a user without a name");
                }
                requireStopped(readArray(userConnections(base, username)));
            }
        }
    }

    private void requireStopped(JsonNode connections) {
        for (JsonNode connection : connections) {
            if (settings.vhost().equals(connection.path("vhost").asText())) {
                throw new IllegalStateException("Stop all RabbitMQ connections to the target vhost before reset");
            }
        }
    }

    private static URI userConnections(URI base, String username) {
        return base.resolve("api/connections/username/" + encodePath(username));
    }

    private static boolean matchesWitness(JsonNode entry, Connection probe, String nonce) {
        String clientName = entry.path("client_properties").path("connection_name").asText();
        if (!clientName.isEmpty()) {
            return nonce.equals(clientName);
        }
        if (!(probe instanceof NetworkConnection network)) {
            return false;
        }
        String[] endpoints = entry.path("name").asText().split(" -> ", -1);
        return endpoints.length == 2
                && matchesSocket(endpoints[0], network.getLocalAddress(), network.getLocalPort())
                && matchesSocket(endpoints[1], network.getAddress(), network.getPort());
    }

    private static boolean matchesSocket(String endpoint, InetAddress address, int port) {
        String suffix = ":" + port;
        if (address == null || port <= 0 || !endpoint.endsWith(suffix)) {
            return false;
        }
        try {
            return address.equals(InetAddress.ofLiteral(endpoint.substring(0, endpoint.length() - suffix.length())));
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private boolean dedicatedUserExists(URI base, String username) throws IOException, InterruptedException {
        if (List.of(".", "..").contains(username)) {
            throw new IllegalArgumentException("RabbitMQ requires dedicated runtime usernames");
        }
        URI user = base.resolve("api/users/" + encodePath(username));
        Response response = request("GET", user, "");
        if (response.status() == 404) {
            return false;
        }
        JsonNode tags = parseRead(response).path("tags");
        if (!tags.isArray() || !tags.isEmpty()) {
            throw new IllegalStateException("RabbitMQ requires unprivileged runtime accounts");
        }
        for (JsonNode permission : readArray(URI.create(user + "/permissions"))) {
            if (!settings.vhost().equals(permission.path("vhost").asText())) {
                throw new IllegalStateException("RabbitMQ runtime accounts must be dedicated to the target vhost");
            }
        }
        return true;
    }

    private JsonNode readArray(URI uri) throws IOException, InterruptedException {
        JsonNode result = read(uri);
        if (!result.isArray()) {
            throw new IllegalStateException("RabbitMQ reset preflight expected an array");
        }
        return result;
    }

    private JsonNode read(URI uri) throws IOException, InterruptedException {
        return parseRead(request("GET", uri, ""));
    }

    private static JsonNode parseRead(Response response) throws IOException {
        if (response.status() != 200) {
            throw new IllegalStateException("RabbitMQ management API read returned HTTP " + response.status());
        }
        return new ObjectMapper().readTree(response.body());
    }

    void reset() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        delete(base.resolve("api/vhosts/" + encodePath(settings.vhost())));
    }

    public void resetAndProvision() throws IOException, InterruptedException {
        reset();
        provisionTopology();
    }

    private void putUser(String username, String password) throws IOException, InterruptedException {
        put(baseUri(settings.managementUrl()).resolve("api/users/" + encodePath(username)),
                "{\"password\":\"" + json(password) + "\",\"tags\":\"\"}");
    }

    private void putPermissions(String username, String configure, String write, String read)
            throws IOException, InterruptedException {
        URI uri = baseUri(settings.managementUrl()).resolve(
                "api/permissions/" + encodePath(settings.vhost()) + "/" + encodePath(username));
        put(uri, "{\"configure\":\"" + json(configure) + "\",\"write\":\"" + json(write)
                + "\",\"read\":\"" + json(read) + "\"}");
    }

    private void putExchange(String name, String type) throws IOException, InterruptedException {
        URI uri = baseUri(settings.managementUrl()).resolve(
                "api/exchanges/" + encodePath(settings.vhost()) + "/" + encodePath(name));
        put(uri, "{\"type\":\"" + type + "\",\"durable\":true,\"auto_delete\":false,"
                + "\"internal\":false,\"arguments\":{}}");
    }

    private void bindQueue(String exchange, String queue, String routingKey) throws IOException, InterruptedException {
        URI uri = baseUri(settings.managementUrl()).resolve("api/bindings/" + encodePath(settings.vhost())
                + "/e/" + encodePath(exchange) + "/q/" + encodePath(queue));
        var response = request("POST", uri, "{\"routing_key\":\"" + json(routingKey) + "\",\"arguments\":{}}");
        if (response.status() < 200 || response.status() >= 300) {
            throw new IllegalStateException("RabbitMQ management API rejected binding with HTTP " + response.status());
        }
    }

    private void putQueue(String name) throws IOException, InterruptedException {
        putQueue(name, "");
    }

    private void putQueue(String name, String arguments) throws IOException, InterruptedException {
        URI uri = baseUri(settings.managementUrl()).resolve(
                "api/queues/" + encodePath(settings.vhost()) + "/" + encodePath(name));
        put(uri, "{\"durable\":true,\"auto_delete\":false,\"arguments\":{"
                + "\"x-queue-type\":\"quorum\",\"x-quorum-initial-group-size\":1" + arguments + "}}");
    }

    private void put(URI uri, String body) throws IOException, InterruptedException {
        Response response = request("PUT", uri, body);
        if (response.status() < 200 || response.status() >= 300) {
            throw new IllegalStateException("RabbitMQ management API rejected provisioning with HTTP "
                    + response.status());
        }
    }

    private void delete(URI uri) throws IOException, InterruptedException {
        Response response = request("DELETE", uri, "");
        if (response.status() != 404 && (response.status() < 200 || response.status() >= 300)) {
            throw new IllegalStateException("RabbitMQ management API rejected reset with HTTP "
                    + response.status());
        }
    }

    private Response request(String method, URI uri, String body) throws IOException, InterruptedException {
        String authorization = "Basic " + Base64.getEncoder().encodeToString(
                (settings.adminUsername() + ":" + settings.adminPassword()).getBytes(StandardCharsets.UTF_8));
        return sender.send(method, uri, authorization, body);
    }

    private static Response send(String method, URI uri, String authorization, String body)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .method(method, body.isEmpty() ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build()
                .send(request, HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body());
    }

    private static URI baseUri(URI configured) {
        String value = configured.toString();
        return URI.create(value.endsWith("/") ? value : value + "/");
    }

    private static String encodePath(String value) {
        var encoded = new StringBuilder();
        for (byte item : value.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = Byte.toUnsignedInt(item);
            if (unsigned >= 'a' && unsigned <= 'z' || unsigned >= 'A' && unsigned <= 'Z'
                    || unsigned >= '0' && unsigned <= '9' || unsigned == '-' || unsigned == '.'
                    || unsigned == '_' || unsigned == '~') {
                encoded.append((char) unsigned);
            } else {
                encoded.append('%').append(String.format("%02X", unsigned));
            }
        }
        return encoded.toString();
    }

    private static String json(String value) {
        var encoded = new StringBuilder();
        for (char character : value.toCharArray()) {
            switch (character) {
                case '\\' -> encoded.append("\\\\");
                case '"' -> encoded.append("\\\"");
                case '\b' -> encoded.append("\\b");
                case '\f' -> encoded.append("\\f");
                case '\n' -> encoded.append("\\n");
                case '\r' -> encoded.append("\\r");
                case '\t' -> encoded.append("\\t");
                default -> {
                    if (character < 0x20) {
                        encoded.append(String.format("\\u%04x", (int) character));
                    } else {
                        encoded.append(character);
                    }
                }
            }
        }
        return encoded.toString();
    }
}
