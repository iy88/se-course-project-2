package io.github.iy88.project2.maintenance.messaging;

import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.maintenance.database.PostgresMaintenance;
import io.github.iy88.project2.maintenance.reset.MaintenanceReset;
import io.github.iy88.project2.maintenance.storage.OssPurge;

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
            return new RabbitMqProvisioner.Response(method.equals("GET") ? 404 : 204);
        });

        provisioner.provision();

        assertEquals(List.of(
                "GET http://127.0.0.1:15672/api/users/publisher",
                "GET http://127.0.0.1:15672/api/users/consumer",
                "PUT http://127.0.0.1:15672/api/users/publisher",
                "PUT http://127.0.0.1:15672/api/users/consumer",
                "PUT http://127.0.0.1:15672/api/vhosts/%2Fproject2",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.task",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.event",
                "PUT http://127.0.0.1:15672/api/exchanges/%2Fproject2/project2.dead",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.dead.quarantine",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.account.email-verification",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.account.email-verification",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.material.extract",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.material.extract",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.runtime.recover",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.runtime.recover",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.statistics.material-open",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.statistics.material-open",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.material.cleanup",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.material.cleanup",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.attachment.cleanup",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.attachment.cleanup",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.course.search",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.course.search",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.index.write",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.index.write",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.index.cleanup",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.index.cleanup",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.account.avatar-cleanup",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.account.avatar-cleanup",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.notification.inbox",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.notification.inbox",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.event.identity.changed.course.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.event/q/"
                        + "project2.event.identity.changed.course.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.event.identity.changed.feedback.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.event/q/"
                        + "project2.event.identity.changed.feedback.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.generation.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.generation.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.deadline.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.deadline.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.qa.title.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.qa.title.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.model.query-embedding.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.model.query-embedding.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.model.rerank.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.model.rerank.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.model.generate.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.model.generate.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.task.model.completed.qa.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.task/q/"
                        + "project2.task.model.completed.qa.0",
                "PUT http://127.0.0.1:15672/api/queues/%2Fproject2/project2.event.qa.question-accepted.statistics.0",
                "POST http://127.0.0.1:15672/api/bindings/%2Fproject2/e/project2.event/q/"
                        + "project2.event.qa.question-accepted.statistics.0",
                "PUT http://127.0.0.1:15672/api/permissions/%2Fproject2/publisher",
                "PUT http://127.0.0.1:15672/api/permissions/%2Fproject2/consumer"),
                requests.stream().map(request -> request.method() + " " + request.uri())
                        .filter(request -> !request.contains(".semantic")).toList());
        assertEquals("Basic " + Base64.getEncoder().encodeToString("admin:admin-secret".getBytes()),
                requests.getFirst().authorization());
        assertEquals("{\"password\":\"publisher-secret\",\"tags\":\"\"}", requests.get(2).body());
        assertEquals(
                "{\"configure\":\"^$\",\"write\":\"^(project2\\\\.task|project2\\\\.event|project2\\\\.dead)$\",\"read\":\"^$\"}",
                requests.get(requests.size() - 2).body());
        assertEquals(
                "{\"configure\":\"^$\",\"write\":\"^$\",\"read\":\"^project2\\\\.(task|event|dead)\\\\..+$\"}",
                requests.getLast().body());
        assertProvisionedBindingBodies(requests);
        assertSemanticBindingBodies(requests);
    }

    private static void assertSemanticBindingBodies(List<Request> requests) {
        assertRequestBody(requests, "/api/queues/%2Fproject2/project2.task.semantic.0",
                "{\"durable\":true,\"auto_delete\":false,\"arguments\":{"
                        + "\"x-queue-type\":\"quorum\",\"x-quorum-initial-group-size\":1,"
                        + "\"x-single-active-consumer\":true,\"x-delivery-limit\":-1}}");
        assertEquals(List.of(
                "{\"routing_key\":\"semantic.vector.project.3\",\"arguments\":{}}",
                "{\"routing_key\":\"semantic.network.refresh.3\",\"arguments\":{}}",
                "{\"routing_key\":\"semantic.personal.refresh.3\",\"arguments\":{}}",
                "{\"routing_key\":\"semantic.corpus.recommend.refresh.3\",\"arguments\":{}}"),
                requests.stream().filter(request -> request.uri().getPath().endsWith(
                        "/e/project2.task/q/project2.task.semantic.3")).map(Request::body).toList());
        assertRequestBody(requests, "/api/bindings/%2Fproject2/e/project2.dead/q/project2.dead.semantic",
                "{\"routing_key\":\"semantic.failed\",\"arguments\":{}}");
    }

    private static void assertProvisionedBindingBodies(List<Request> requests) {
        assertRequestBody(requests,
                "/api/queues/%2Fproject2/project2.task.course.search",
                "{\"durable\":true,\"auto_delete\":false,\"arguments\":{"
                        + "\"x-queue-type\":\"quorum\",\"x-quorum-initial-group-size\":1}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.course.search",
                "{\"routing_key\":\"course.search\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.index.write",
                "{\"routing_key\":\"qa.index.write\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.index.cleanup",
                "{\"routing_key\":\"qa.index.cleanup\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.notification.inbox",
                "{\"routing_key\":\"notification.inbox\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.event/q/project2.event.identity.changed.course.0",
                "{\"routing_key\":\"identity.changed.course.0\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.event/q/project2.event.identity.changed.feedback.0",
                "{\"routing_key\":\"identity.changed.feedback.0\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.generation.0",
                "{\"routing_key\":\"qa.generation.0\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.deadline.0",
                "{\"routing_key\":\"qa.deadline.0\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.title.0",
                "{\"routing_key\":\"qa.title.0\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.event/q/project2.event.qa.question-accepted.statistics.0",
                "{\"routing_key\":\"qa.question-accepted.statistics.0\",\"arguments\":{}}");
    }

    @Test
    void provisionsQaTopologyForEveryConfiguredShard() throws Exception {
        var requests = new ArrayList<Request>();
        var settings = new MessagingSettings("127.0.0.1", 5672, "/project2",
                URI.create("http://127.0.0.1:15672"), "admin", "admin-secret",
                "publisher", "publisher-secret", "consumer", "consumer-secret", 2);
        var provisioner = new RabbitMqProvisioner(settings, (method, uri, authorization, body) -> {
            requests.add(new Request(method, uri, authorization, body));
            return new RabbitMqProvisioner.Response(method.equals("GET") ? 404 : 204);
        });

        provisioner.provision();

        long qaQueues = requests.stream()
                .filter(request -> request.method().equals("PUT"))
                .filter(request -> request.uri().getPath().contains("/api/queues/"))
                .filter(request -> request.uri().getPath().contains(".qa.generation.")
                        || request.uri().getPath().contains(".qa.deadline.")
                        || request.uri().getPath().contains(".model.")
                        || request.uri().getPath().contains(".qa.question-accepted.statistics."))
                .count();
        assertEquals(14, qaQueues);
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.task/q/project2.task.qa.generation.1",
                "{\"routing_key\":\"qa.generation.1\",\"arguments\":{}}");
        assertRequestBody(requests,
                "/api/bindings/%2Fproject2/e/project2.event/q/project2.event.qa.question-accepted.statistics.1",
                "{\"routing_key\":\"qa.question-accepted.statistics.1\",\"arguments\":{}}");
    }

    @Test
    void initializationPreservesExistingUserPasswords() throws Exception {
        var requests = new ArrayList<Request>();
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            requests.add(new Request(method, uri, authorization, body));
            if (method.equals("GET")) {
                return new RabbitMqProvisioner.Response(200,
                        uri.getPath().endsWith("/permissions") ? "[]" : "{\"tags\":[]}");
            }
            return new RabbitMqProvisioner.Response(204);
        });
        provisioner.provision();
        org.junit.jupiter.api.Assertions.assertTrue(requests.stream().noneMatch(request ->
                request.method().equals("PUT") && request.uri().getPath().startsWith("/api/users/")));
    }

    @Test
    void reportsManagementApiRejectionWithoutLeakingAResponseBody() {
        var provisioner = new RabbitMqProvisioner(settings(),
                (method, uri, authorization, body) -> new RabbitMqProvisioner.Response(401));

        var error = assertThrows(IllegalStateException.class, provisioner::provision);
        assertEquals("RabbitMQ management API read returned HTTP 401", error.getMessage());
    }

    @Test
    void resetRebuildsTheVhostWithoutMutatingRuntimeAccounts() throws Exception {
        var requests = new ArrayList<Request>();
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            requests.add(new Request(method, uri, authorization, body));
            return new RabbitMqProvisioner.Response(method.equals("DELETE") ? 404 : 204);
        });

        provisioner.resetAndProvision();

        assertEquals("DELETE", requests.getFirst().method());
        assertEquals("/api/vhosts//project2", requests.getFirst().uri().getPath());
        org.junit.jupiter.api.Assertions.assertTrue(requests.stream()
                .noneMatch(request -> request.uri().getPath().startsWith("/api/users/")));
        assertEquals(77, requests.size());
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

    @Test
    void resetPreflightRequiresManagementToObserveTheAmqpConnection() throws Exception {
        assertDeploymentWitness(true);
        assertDeploymentWitness(false);
    }

    private void assertDeploymentWitness(boolean sameDeployment) throws Exception {
        var nonce = new java.util.concurrent.atomic.AtomicReference<String>();
        var connection = org.mockito.Mockito.mock(com.rabbitmq.client.Connection.class);
        org.mockito.Mockito.when(connection.isOpen()).thenReturn(true, false);
        var postgres = org.mockito.Mockito.mock(PostgresMaintenance.class);
        @SuppressWarnings("unchecked")
        io.lettuce.core.api.sync.RedisCommands<String, String> redis =
                org.mockito.Mockito.mock(io.lettuce.core.api.sync.RedisCommands.class);
        var material = org.mockito.Mockito.mock(OssPurge.Inventory.class);
        var qa = org.mockito.Mockito.mock(OssPurge.Inventory.class);
        var provisioner = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            assertEquals("GET", method);
            return switch (uri.getPath()) {
                case "/api/whoami" -> new RabbitMqProvisioner.Response(200, "{\"tags\":[\"administrator\"]}");
                case "/api/health/checks/port-listener/5672" -> new RabbitMqProvisioner.Response(200, "{}");
                case "/api/connections" -> new RabbitMqProvisioner.Response(200, nonce.get() == null || !sameDeployment
                        ? "[]" : witnessEntry(nonce.get()));
                case "/api/users" -> throw new AssertionError("Full connection listing already contains the witness");
                case "/api/users/publisher", "/api/users/consumer" -> new RabbitMqProvisioner.Response(200, "{\"tags\":[]}");
                case "/api/users/publisher/permissions", "/api/users/consumer/permissions" ->
                        new RabbitMqProvisioner.Response(200, "[]");
                case "/api/connections/username/admin" -> new RabbitMqProvisioner.Response(200,
                        witnessEntry(sameDeployment ? nonce.get() : "another-deployment"));
                default -> throw new AssertionError(uri);
            };
        }, (settings, name) -> {
            nonce.set(name);
            return connection;
        });

        if (sameDeployment) {
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(provisioner::checkResetTarget);
        } else {
            var error = assertThrows(IllegalStateException.class,
                    () -> MaintenanceReset.preflight(postgres, provisioner, settings(), redis, material, qa));
            assertEquals("RabbitMQ Management API cannot see the AMQP reset witness", error.getMessage());
            org.mockito.Mockito.verify(postgres).checkResetTarget();
            org.mockito.Mockito.verifyNoMoreInteractions(postgres);
            org.mockito.Mockito.verifyNoInteractions(redis, material, qa);
        }
        org.mockito.Mockito.verify(connection).close();
    }

    private static String witnessEntry(String name) {
        return """
                [{"user":"admin","vhost":"/","client_properties":{"connection_name":"%s"}}]
                """.formatted(name);
    }

    @Test
    void usesBothSocketEndpointsWhenMetricsAreDisabledAndStillDetectsActiveClients() throws Exception {
        var socket = org.mockito.Mockito.mock(com.rabbitmq.client.impl.NetworkConnection.class,
                org.mockito.Mockito.withSettings().extraInterfaces(com.rabbitmq.client.Connection.class));
        var connection = (com.rabbitmq.client.Connection) socket;
        var localhost = java.net.InetAddress.ofLiteral("127.0.0.1");

        org.mockito.Mockito.when(socket.getLocalAddress()).thenReturn(localhost);
        org.mockito.Mockito.when(socket.getLocalPort()).thenReturn(45678);
        org.mockito.Mockito.when(socket.getAddress()).thenReturn(localhost);
        org.mockito.Mockito.when(socket.getPort()).thenReturn(5672);
        var matching = new java.util.concurrent.atomic.AtomicBoolean(true);
        var busy = new java.util.concurrent.atomic.AtomicBoolean(false);
        var rabbit = new RabbitMqProvisioner(settings(), (method, uri, authorization, body) -> {
            assertEquals("GET", method);
            return switch (uri.getPath()) {
                case "/api/whoami" -> new RabbitMqProvisioner.Response(200, "{\"tags\":[\"administrator\"]}");
                case "/api/health/checks/port-listener/5672" -> new RabbitMqProvisioner.Response(200, "{}");
                case "/api/connections" -> new RabbitMqProvisioner.Response(200, "[]");
                case "/api/users/publisher", "/api/users/consumer" -> new RabbitMqProvisioner.Response(200, "{\"tags\":[]}");
                case "/api/users/publisher/permissions", "/api/users/consumer/permissions" ->
                        new RabbitMqProvisioner.Response(200, "[]");
                case "/api/users" -> new RabbitMqProvisioner.Response(200, "[{\"name\":\"publisher\"}]");
                case "/api/connections/username/admin" -> new RabbitMqProvisioner.Response(200, """
                        [{"user":"admin","vhost":"/","name":"127.0.0.1:45678 -> 127.0.0.1:%d"}]
                        """.formatted(matching.get() ? 5672 : 5673));
                case "/api/connections/username/publisher" -> new RabbitMqProvisioner.Response(200,
                        busy.get() ? "[{\"vhost\":\"/project2\"}]" : "[]");
                default -> throw new AssertionError(uri);
            };
        }, (ignored, nonce) -> {
            org.mockito.Mockito.when(connection.isOpen()).thenReturn(true, false);
            return connection;
        });

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(rabbit::checkResetTarget);
        matching.set(false);
        assertThrows(IllegalStateException.class, rabbit::checkResetTarget);
        matching.set(true);
        busy.set(true);
        var failure = assertThrows(IllegalStateException.class, rabbit::checkResetTarget);
        assertEquals("Stop all RabbitMQ connections to the target vhost before reset", failure.getMessage());
    }

    private static void assertRequestBody(List<Request> requests, String path, String expected) {
        assertEquals(expected, requests.stream()
                .filter(request -> request.uri().getRawPath().equals(path))
                .findFirst()
                .orElseThrow()
                .body());
    }

    private static MessagingSettings settings() {
        return new MessagingSettings("127.0.0.1", 5672, "/project2",
                URI.create("http://127.0.0.1:15672"), "admin", "admin-secret",
                "publisher", "publisher-secret", "consumer", "consumer-secret");
    }

    private record Request(String method, URI uri, String authorization, String body) {}
}
