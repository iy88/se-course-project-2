package io.github.iy88.project2.account.testsupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads messages from a Mailpit test inbox through its HTTP API. */
public final class MailpitInbox {
    private static final Duration POLL = Duration.ofMillis(250);
    private final URI base;
    private final String authorization;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final Set<String> seen = new HashSet<>();

    public MailpitInbox(String url, String username, String password) {
        String normalized = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        base = URI.create(normalized);
        authorization = username == null ? null : "Basic " + Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public Mail await(String recipient, String subject, Duration timeout) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            for (JsonNode message : messages()) {
                String id = text(message, "ID", "id");
                if (id.isEmpty() || seen.contains(id) || !matches(message, recipient, subject)) {
                    continue;
                }
                Mail mail = fetch(id);
                if (mail.subject().contains(subject) && matches(mail.to(), recipient)) {
                    seen.add(id);
                    return mail;
                }
            }
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("Expected test email was not received");
            }
            Thread.sleep(POLL.toMillis());
        }
    }

    public int count(String recipient, String subject) throws IOException, InterruptedException {
        int count = 0;
        for (JsonNode message : messages()) {
            if (matches(message, recipient, subject)) {
                count++;
            }
        }
        return count;
    }

    private Mail fetch(String id) throws IOException, InterruptedException {
        JsonNode message = get("/api/v1/message/" + id);
        return new Mail(id, text(message, "Subject", "subject"), text(message, "HTML", "html"),
                addresses(message));
    }

    private List<JsonNode> messages() throws IOException, InterruptedException {
        JsonNode array = get("/api/v1/messages?limit=100").path("messages");
        var result = new ArrayList<JsonNode>();
        for (int index = 0; index < array.size(); index++) {
            result.add(array.get(index));
        }
        return result;
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(10)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        var response = http.send(request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Test inbox returned HTTP " + response.statusCode());
        }
        return json.readTree(response.body());
    }

    private static boolean matches(JsonNode message, String recipient, String subject) {
        return text(message, "Subject", "subject").contains(subject)
                && matches(addresses(message), recipient);
    }

    private static boolean matches(List<String> addresses, String recipient) {
        return addresses.stream().anyMatch(address -> address.equalsIgnoreCase(recipient));
    }

    private static List<String> addresses(JsonNode message) {
        JsonNode array = message.path("To").isArray() ? message.path("To") : message.path("to");
        var result = new ArrayList<String>();
        for (int index = 0; index < array.size(); index++) {
            result.add(text(array.get(index), "Address", "address"));
        }
        return result;
    }

    private static String text(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && !value.isNull()) {
                return value.asText();
            }
        }
        return "";
    }

    public record Mail(String id, String subject, String html, List<String> to) { }
}
