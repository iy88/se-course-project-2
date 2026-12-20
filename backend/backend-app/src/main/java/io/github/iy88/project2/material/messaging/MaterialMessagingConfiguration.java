package io.github.iy88.project2.material.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;

import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** RabbitMQ wiring for worker-only material task consumers. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class MaterialMessagingConfiguration {
    @Bean
    TransactionRunner materialTransactionRunner(PlatformTransactionManager transactions) {
        return new SpringTransactionRunner(transactions);
    }

    @Bean(destroyMethod = "close")
    MaterialMessaging materialMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialExtractions extractions, MaterialCleanups cleanups, Clock clock,
            Environment environment) {
        var consume = rabbit(environment);
        var limits = new MaterialMessaging.Limits(
                environment.getProperty("MATERIAL_MQ_EXTRACTION_CONCURRENCY", Integer.class, 1),
                environment.getProperty("MATERIAL_MQ_EXTRACTION_PREFETCH", Integer.class, 1),
                environment.getProperty("MATERIAL_MQ_CLEANUP_CONCURRENCY", Integer.class, 2),
                environment.getProperty("MATERIAL_MQ_CLEANUP_PREFETCH", Integer.class, 2));
        return new MaterialMessaging(runtime, receipts, transactions, extractions, cleanups, clock,
                consume, limits);
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(positive(environment, "MATERIAL_MQ_CONNECTION_TIMEOUT_MS", 3000));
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
