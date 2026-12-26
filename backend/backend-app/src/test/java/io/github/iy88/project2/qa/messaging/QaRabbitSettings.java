package io.github.iy88.project2.qa.messaging;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/** Validate the isolated QA broker before creating any client or touching shared queue names. */
record QaRabbitSettings(String host, String port, String vhost,
        String adminUsername, String adminPassword,
        String publisherUsername, String publisherPassword,
        String consumerUsername, String consumerPassword) {
    static QaRabbitSettings load(Path file) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        String host = required(properties, "RABBITMQ_HOST");
        String port = required(properties, "RABBITMQ_PORT");
        String vhost = required(properties, "RABBITMQ_VHOST");
        validateTarget(host, port, vhost, System.getProperty("it.testRabbitPort"),
                System.getProperty("it.testRabbitVhost"));
        return new QaRabbitSettings(host, port, vhost,
                required(properties, "RABBITMQ_ADMIN_USERNAME"),
                required(properties, "RABBITMQ_ADMIN_PASSWORD"),
                required(properties, "RABBITMQ_PUBLISHER_USERNAME"),
                required(properties, "RABBITMQ_PUBLISHER_PASSWORD"),
                required(properties, "RABBITMQ_CONSUMER_USERNAME"),
                required(properties, "RABBITMQ_CONSUMER_PASSWORD"));
    }

    static void validateTarget(String host, String port, String vhost, String expectedPort, String expectedVhost) {
        if (!"127.0.0.1".equals(host) && !"::1".equals(host)) {
            throw new IllegalArgumentException("Loopback RabbitMQ required");
        }
        if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535
                || expectedPort != null && !expectedPort.equals(port)) {
            throw new IllegalArgumentException("Isolated test port required");
        }
        if (vhost == null || !vhost.matches("sk03-(ci|qa-it-[a-z0-9][a-z0-9-]{0,63})")
                || expectedVhost != null && !expectedVhost.equals(vhost)) {
            throw new IllegalArgumentException("Dedicated sk03-ci or sk03-qa-it-* vhost required");
        }
    }

    Connection adminConnection() throws IOException, TimeoutException {
        return client(adminUsername, adminPassword).newConnection();
    }

    CachingConnectionFactory publisherConnection() {
        var publisher = new CachingConnectionFactory(client(publisherUsername, publisherPassword));
        publisher.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publisher.setPublisherReturns(true);
        return publisher;
    }

    CachingConnectionFactory consumerConnection() {
        return new CachingConnectionFactory(client(consumerUsername, consumerPassword));
    }

    private ConnectionFactory client(String username, String password) {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(Integer.parseInt(port));
        factory.setVirtualHost(vhost);
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setAutomaticRecoveryEnabled(false);
        return factory;
    }

    @Override
    public String toString() {
        return "QaRabbitSettings[isolated]";
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }
}
