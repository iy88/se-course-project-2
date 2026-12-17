package io.github.iy88.project2.notification.runtime;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.notification.NotificationInboxService;

import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires notification.inbox publication and consumption when the RabbitMQ deployment is configured. */
@Configuration(proxyBeanMethods = false)
class NotificationMessagingConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "RABBITMQ_HOST")
    NotificationMessaging notificationMessaging(OutboxStore outbox, RuntimeStateStore runtime,
            ConsumerReceiptStore receipts, TransactionRunner transactions, NotificationInboxService inbox,
            Clock clock, Environment environment, DataSource dataSource) {
        var publish = rabbit(environment, "RABBITMQ_PUBLISHER");
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        var consume = rabbit(environment, "RABBITMQ_CONSUMER");
        int confirmTimeout = positive(environment, "NOTIFICATION_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3000);
        var limits = new NotificationMessaging.Limits(
                environment.getProperty("NOTIFICATION_MQ_PUBLISH_BATCH", Integer.class, 20),
                environment.getProperty("NOTIFICATION_MQ_CONSUMER_CONCURRENCY", Integer.class, 1),
                environment.getProperty("NOTIFICATION_MQ_CONSUMER_PREFETCH", Integer.class, 1));
        return new NotificationMessaging(outbox, runtime, receipts, transactions, inbox, clock, publish, consume,
                Duration.ofMillis(confirmTimeout), limits, dataSource);
    }

    private static CachingConnectionFactory rabbit(Environment environment, String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, role + "_USERNAME"));
        client.setPassword(required(environment, role + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(positive(environment, "NOTIFICATION_MQ_CONNECTION_TIMEOUT_MS", 3000));
        return new CachingConnectionFactory(client);
    }

    private static int positive(Environment environment, String key, int fallback) {
        int value = environment.getProperty(key, Integer.class, fallback);
        if (value < 1) {
            throw new IllegalArgumentException(key + " must be positive.");
        }
        return value;
    }

    private static String required(Environment environment, String key) {
        String value = environment.getRequiredProperty(key);
        if (value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
