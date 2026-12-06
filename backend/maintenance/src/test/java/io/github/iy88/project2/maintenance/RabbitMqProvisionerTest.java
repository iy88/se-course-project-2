package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;

class RabbitMqProvisionerTest {

    @Test
    void createsVhostAccountsAndLeastPrivilegePermissions() throws Exception {
        var requests = new ArrayList<Request>();
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            requests.add(new Request(method, uri, authorization, body));
            return new RabbitMqProvisioner.Response(204);
        });

        provisioner.provision();

        assertEquals(List.of(
                "PUT http://127.0.0.1:15672/api/vhosts/%2Fproject2",
                "PUT http://127.0.0.1:15672/api/users/publisher",
                "PUT http://127.0.0.1:15672/api/users/consumer",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.task",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.event",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.dead",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.dead.quarantine",
                "PUT http://127.0.0.1:15672/api/permissions/%2Fproject2/publisher",
                "PUT http://127.0.0.1:15672/api/permissions/%2Fproject2/consumer"),
                requests.stream().map(request -> request.method() + " " + request.uri()).toList());
        assertEquals("Basic " + Base64.getEncoder().encodeToString("admin:admin-secret".getBytes()),
                requests.getFirst().authorization());
        assertEquals("{\"password\":\"publisher-secret\",\"tags\":\"\"}", requests.get(1).body());
        assertEquals(
                "{\"configure\":\"^$\",\"write\":\"^(project2\\\\.task|project2\\\\.event)$\",\"read\":\"^$\"}",
                requests.get(7).body());
        assertEquals(
                "{\"configure\":\"^$\",\"write\":\"^$\",\"read\":\"^project2\\\\.(task|event|dead)\\\\..+$\"}",
                requests.get(8).body());
    }

    @Test
    void reportsManagementApiRejectionWithoutLeakingAResponseBody() {
        var provisioner = new RabbitMqProvisioner(settings(),
                (method, uri, authorization, body) -> new RabbitMqProvisioner.Response(401));

        var error = assertThrows(IllegalStateException.class, provisioner::provision);
        assertEquals("RabbitMQ management API rejected provisioning with HTTP 401", error.getMessage());
    }

    @Test
    void resetDeletesBothRuntimeAccountsAndTheVhostIdempotently() throws Exception {
        var requests = new ArrayList<Request>();
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            requests.add(new Request(method, uri, authorization, body));
            return new RabbitMqProvisioner.Response(404);
        });

        provisioner.reset();

        assertEquals(List.of(
                "DELETE http://127.0.0.1:15672/api/users/publisher",
                "DELETE http://127.0.0.1:15672/api/users/consumer",
                "DELETE http://127.0.0.1:15672/api/vhosts/%2Fproject2"),
                requests.stream().map(request -> request.method() + " " + request.uri()).toList());
    }

    @Test
    void resetPreflightRejectsActiveConnectionsAndSharedAccountsUsingOnlyReads() throws Exception {
        assertResetPreflightRejects("[{\"vhost\":\"/project2\"}]", "[]", "Stop all RabbitMQ connections");
        assertResetPreflightRejects("[]", "[{\"vhost\":\"/another-app\"}]", "dedicated to the target vhost");
    }

    private void assertResetPreflightRejects(String connections, String permissions, String reason) {
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            assertEquals("GET", method);
            String response = switch (uri.getPath()) {
                case "/api/whoami" -> "{\"tags\":[\"administrator\"]}";
                case "/api/health/checks/port-listener/5672" -> "{\"status\":\"ok\"}";
                case "/api/connections" -> connections;
                case "/api/users/publisher" -> "{\"tags\":[]}";
                case "/api/users/publisher/permissions" -> permissions;
                default -> throw new AssertionError(uri);
            };
            return new RabbitMqProvisioner.Response(200, response);
        });

        var error = assertThrows(IllegalStateException.class, provisioner::checkResetTarget);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains(reason));
    }

    private static MessagingSettings settings() {
        return new MessagingSettings("127.0.0.1", 5672, "/project2",
                URI.create("http://127.0.0.1:15672"), "admin", "admin-secret",
                "publisher", "publisher-secret", "consumer", "consumer-secret");
    }

    private record Request(String method, URI uri, String authorization, String body) {}
}
