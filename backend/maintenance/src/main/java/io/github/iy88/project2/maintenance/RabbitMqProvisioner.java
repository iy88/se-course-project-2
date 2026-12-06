package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

final class RabbitMqProvisioner {

    private static final String ALLOWED_EXCHANGES = "^(project2\\.task|project2\\.event)$";
    private static final String ALLOWED_QUEUES = "^project2\\.(task|event|dead)\\..+$";
    private static final String NONE = "^$";

    @FunctionalInterface
    interface RequestSender {
        Response send(String method, URI uri, String authorization, String body)
                throws IOException, InterruptedException;
    }

    record Response(int status) {}

    private final MessagingSettings settings;
    private final RequestSender sender;

    RabbitMqProvisioner(MessagingSettings settings) {
        this(settings, RabbitMqProvisioner::send);
    }

    RabbitMqProvisioner(MessagingSettings settings, RequestSender sender) {
        this.settings = settings;
        this.sender = sender;
    }

    void provision() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        put(base.resolve("api/vhosts/" + encodePath(settings.vhost())), "{}");
        putUser(settings.publisherUsername(), settings.publisherPassword());
        putUser(settings.consumerUsername(), settings.consumerPassword());
        putExchange("project2.task", "direct");
        putExchange("project2.event", "topic");
        putExchange("project2.dead", "direct");
        putQueue("project2.dead.quarantine");
        putPermissions(settings.publisherUsername(), NONE, ALLOWED_EXCHANGES, NONE);
        putPermissions(settings.consumerUsername(), NONE, NONE, ALLOWED_QUEUES);
    }

    void reset() throws IOException, InterruptedException {
        URI base = baseUri(settings.managementUrl());
        delete(base.resolve("api/users/" + encodePath(settings.publisherUsername())));
        delete(base.resolve("api/users/" + encodePath(settings.consumerUsername())));
        delete(base.resolve("api/vhosts/" + encodePath(settings.vhost())));
    }

    void resetAndProvision() throws IOException, InterruptedException {
        reset();
        provision();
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

    private void putQueue(String name) throws IOException, InterruptedException {
        URI uri = baseUri(settings.managementUrl()).resolve(
                "api/queues/" + encodePath(settings.vhost()) + "/" + encodePath(name));
        put(uri, "{\"durable\":true,\"auto_delete\":false,\"arguments\":{"
                + "\"x-queue-type\":\"quorum\",\"x-quorum-initial-group-size\":1}}");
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
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build()
                .send(request, HttpResponse.BodyHandlers.discarding());
        return new Response(response.statusCode());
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
