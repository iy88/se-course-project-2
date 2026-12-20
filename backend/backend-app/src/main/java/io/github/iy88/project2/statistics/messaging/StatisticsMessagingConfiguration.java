package io.github.iy88.project2.statistics.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.statistics.MaterialOpenProjectionWorker;

import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Worker-role RabbitMQ consumer wiring for the statistics.material-open task. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class StatisticsMessagingConfiguration {
    @Bean(destroyMethod = "close")
    StatisticsMessaging statisticsMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            PlatformTransactionManager transactions, MaterialOpenProjectionWorker projection, Clock clock,
            Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(positive(environment, "STATISTICS_MQ_CONNECTION_TIMEOUT_MS", 3000));
        var limits = new StatisticsMessaging.Limits(
                positive(environment, "STATISTICS_MQ_CONSUMER_CONCURRENCY", 1),
                positive(environment, "STATISTICS_MQ_CONSUMER_PREFETCH", 4));
        var connection = new CachingConnectionFactory(client);
        return new StatisticsMessaging(runtime, receipts, new SpringTransactionRunner(transactions),
                projection, clock, connection, limits);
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
