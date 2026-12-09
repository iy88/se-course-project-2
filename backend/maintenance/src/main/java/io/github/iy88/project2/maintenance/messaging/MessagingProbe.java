package io.github.iy88.project2.maintenance.messaging;

import io.github.iy88.project2.maintenance.config.MessagingSettings;

import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.util.concurrent.TimeoutException;

public final class MessagingProbe {

    private static final int TIMEOUT_MILLIS = 5000;

    private MessagingProbe() {}

    public static void verify(MessagingSettings settings) throws IOException, TimeoutException {
        verifyConnection(settings, settings.publisherUsername(), settings.publisherPassword());
        verifyConnection(settings, settings.consumerUsername(), settings.consumerPassword());
    }

    private static void verifyConnection(MessagingSettings settings, String username, String password)
            throws IOException, TimeoutException {
        try (var connection = connect(settings, settings.vhost(), username, password, "project2-maintenance-probe")) {
            connection.createChannel().close();
        }
    }

    static Connection openResetWitness(MessagingSettings settings, String name) throws IOException {
        try {
            return connect(settings, "/", settings.adminUsername(), settings.adminPassword(), name);
        } catch (TimeoutException failure) {
            throw new IOException("RabbitMQ reset witness connection timed out", failure);
        }
    }

    private static Connection connect(MessagingSettings settings, String vhost, String username,
            String password, String name) throws IOException, TimeoutException {
        var factory = new ConnectionFactory();
        factory.setHost(settings.host());
        factory.setPort(settings.port());
        factory.setVirtualHost(vhost);
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setConnectionTimeout(TIMEOUT_MILLIS);
        factory.setHandshakeTimeout(TIMEOUT_MILLIS);
        factory.setShutdownTimeout(TIMEOUT_MILLIS);
        factory.setAutomaticRecoveryEnabled(false);
        return factory.newConnection(name);
    }
}
