package io.github.iy88.project2.maintenance;

import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.util.concurrent.TimeoutException;

final class MessagingProbe {

    private static final int TIMEOUT_MILLIS = 5000;

    private MessagingProbe() {}

    static void verify(MessagingSettings settings) throws IOException, TimeoutException {
        verifyConnection(settings, settings.publisherUsername(), settings.publisherPassword());
        verifyConnection(settings, settings.consumerUsername(), settings.consumerPassword());
    }

    private static void verifyConnection(MessagingSettings settings, String username, String password)
            throws IOException, TimeoutException {
        var factory = new ConnectionFactory();
        factory.setHost(settings.host());
        factory.setPort(settings.port());
        factory.setVirtualHost(settings.vhost());
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setConnectionTimeout(TIMEOUT_MILLIS);
        factory.setHandshakeTimeout(TIMEOUT_MILLIS);
        factory.setAutomaticRecoveryEnabled(false);
        try (var connection = factory.newConnection("project2-maintenance-probe")) {
            connection.createChannel().close();
        }
    }
}
