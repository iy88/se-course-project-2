package io.github.iy88.project2.material.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;

import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * RabbitMQ wiring for material tasks. The broker connection is created only when the deployment
 * supplies RabbitMQ settings; scans and cleanup still work through the durable database state.
 */
@Configuration(proxyBeanMethods = false)
class MaterialMessagingConfiguration {
    @Bean
    @ConditionalOnMissingBean(TransactionRunner.class)
    TransactionRunner materialTransactionRunner(PlatformTransactionManager transactions) {
        return new SpringTransactionRunner(transactions);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "RABBITMQ_HOST")
    MaterialMessaging materialMessaging(OutboxStore outbox, RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            TransactionRunner transactions, MaterialExtractions extractions, MaterialCleanups cleanups, Clock clock,
            Environment environment, DataSource dataSource) {
        var publish = rabbit(environment, "RABBITMQ_PUBLISHER");
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        var consume = rabbit(environment, "RABBITMQ_CONSUMER");
        int confirmTimeout = positive(environment, "MATERIAL_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3000);
        var limits = new MaterialMessaging.Limits(
                environment.getProperty("MATERIAL_OUTBOX_PUBLISH_BATCH_SIZE", Integer.class, 20),
                environment.getProperty("MATERIAL_MQ_EXTRACTION_CONCURRENCY", Integer.class, 1),
                environment.getProperty("MATERIAL_MQ_EXTRACTION_PREFETCH", Integer.class, 1),
                environment.getProperty("MATERIAL_MQ_CLEANUP_CONCURRENCY", Integer.class, 1),
                environment.getProperty("MATERIAL_MQ_CLEANUP_PREFETCH", Integer.class, 1));
        return new MaterialMessaging(outbox, runtime, receipts, transactions, extractions, cleanups, clock,
                publish, consume, Duration.ofMillis(confirmTimeout), limits, dataSource);
    }

    private static CachingConnectionFactory rabbit(Environment environment, String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, role + "_USERNAME"));
        client.setPassword(required(environment, role + "_PASSWORD"));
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
