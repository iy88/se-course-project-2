package io.github.iy88.project2.statistics.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Worker-role RabbitMQ consumer wiring for the QA question-activity projection. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class QuestionActivityMessagingConfiguration {
    @Bean(destroyMethod = "close")
    QuestionActivityMessaging questionActivityMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            PlatformTransactionManager transactions, ObjectProvider<QuestionActivityPort> facts,
            QuestionActivityProjector projector, Clock clock, Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(
                positive(environment, "QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS", 3000));
        var limits = new QuestionActivityMessaging.Limits(
                positive(environment, "QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY", 1),
                positive(environment, "QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH", 1));
        int shardCount = environment.getProperty("QA_MQ_SHARD_COUNT", Integer.class, 1);
        if (shardCount < 1 || shardCount > 256) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be between 1 and 256");
        }
        var connection = new CachingConnectionFactory(client);
        return new QuestionActivityMessaging(runtime, receipts, new SpringTransactionRunner(transactions),
                facts.getIfAvailable(), projector, clock, connection, shardCount, limits);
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
