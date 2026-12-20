package io.github.iy88.project2.statistics;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Command;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.TrafficListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loads the isolated local RabbitMQ settings for the statistics redelivery integration test and
 * observes broker redelivery, requeueing NACKs and acknowledgements without exposing credentials.
 */
final class StatisticsRabbitTestEnvironment {
    private static final String DEDICATED_VHOST = "sk03-ci";
    private static final List<String> LOOPBACK_HOSTS = List.of("127.0.0.1", "::1", "[::1]");

    private final ConnectionFactory connectionFactory = new ConnectionFactory();
    private final AtomicInteger redeliveries = new AtomicInteger();
    private final AtomicInteger requeuedNacks = new AtomicInteger();
    private final AtomicInteger acknowledgements = new AtomicInteger();

    private StatisticsRabbitTestEnvironment(String host, int port, String vhost, String username,
            String password) {
        connectionFactory.setHost(host);
        connectionFactory.setPort(port);
        connectionFactory.setVirtualHost(vhost);
        connectionFactory.setUsername(username);
        connectionFactory.setPassword(password);
        connectionFactory.setTrafficListener(new TrafficListener() {
            @Override
            public void read(Command command) {
                if (command.getMethod() instanceof AMQP.Basic.Deliver deliver && deliver.getRedelivered()) {
                    redeliveries.incrementAndGet();
                }
            }

            @Override
            public void write(Command command) {
                if (command.getMethod() instanceof AMQP.Basic.Nack nack && nack.getRequeue()) {
                    requeuedNacks.incrementAndGet();
                } else if (command.getMethod() instanceof AMQP.Basic.Ack) {
                    acknowledgements.incrementAndGet();
                }
            }
        });
    }

    static StatisticsRabbitTestEnvironment load(Path envFile) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(envFile, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        if (!"dev".equals(properties.getProperty("APP_ENV"))) {
            throw new IllegalArgumentException("Statistics RabbitMQ test configuration must set APP_ENV=dev");
        }
        String host = required(properties, "RABBITMQ_HOST");
        if (!LOOPBACK_HOSTS.contains(host)) {
            throw new IllegalArgumentException("Statistics RabbitMQ test configuration must use a loopback host");
        }
        int port = parsePort(required(properties, "RABBITMQ_PORT"), "RABBITMQ_PORT");
        String vhost = required(properties, "RABBITMQ_VHOST");
        if (!DEDICATED_VHOST.equals(vhost)) {
            throw new IllegalArgumentException(
                    "Statistics RabbitMQ test configuration must use the dedicated sk03-ci vhost");
        }
        return new StatisticsRabbitTestEnvironment(host, port, vhost,
                required(properties, "RABBITMQ_ADMIN_USERNAME"),
                required(properties, "RABBITMQ_ADMIN_PASSWORD"));
    }

    static StatisticsRabbitTestEnvironment legacy() {
        int port = parsePort(requiredSystemProperty("it.testRabbitPort"), "it.testRabbitPort");
        String username = System.getProperty("it.testRabbitUsername", "guest");
        String password = System.getProperty("it.testRabbitPassword", "guest");
        String vhost = System.getProperty("it.testRabbitVhost");
        return new StatisticsRabbitTestEnvironment("127.0.0.1", port,
                vhost == null || vhost.isBlank() ? "/" : vhost, username, password);
    }

    ConnectionFactory connectionFactory() {
        return connectionFactory;
    }

    int redeliveries() {
        return redeliveries.get();
    }

    int requeuedNacks() {
        return requeuedNacks.get();
    }

    int acknowledgements() {
        return acknowledgements.get();
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    private static String requiredSystemProperty(String key) {
        String value = System.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(key + " is required");
        }
        return value;
    }

    private static int parsePort(String value, String key) {
        try {
            int port = Integer.parseInt(value);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException(key + " must be a valid TCP port");
            }
            return port;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be a valid TCP port", invalid);
        }
    }
}
