package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.kernel.AccountIdentityChangeService;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;

import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires the worker-only identity.changed course and feedback consumers. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class IdentityChangeMessagingConfiguration {
    @Bean(destroyMethod = "close")
    IdentityChangeMessaging identityChangeMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
            PlatformTransactionManager transactions, AccountIdentityChangeService changes,
            CourseMaintenanceService courseMaintenance, FeedbackHandling feedbackHandling, Environment environment) {
        var consume = rabbit(environment);
        var limits = new IdentityChangeMessaging.Limits(
                positive(environment, "IDENTITY_CHANGE_MQ_COURSE_CONSUMER_CONCURRENCY", 2),
                positive(environment, "IDENTITY_CHANGE_MQ_COURSE_CONSUMER_PREFETCH", 2),
                positive(environment, "IDENTITY_CHANGE_MQ_FEEDBACK_CONSUMER_CONCURRENCY", 2),
                positive(environment, "IDENTITY_CHANGE_MQ_FEEDBACK_CONSUMER_PREFETCH", 2));
        TransactionRunner runner = new SpringTransactionRunner(transactions);
        return new IdentityChangeMessaging(runtime, receipts, runner, changes, courseMaintenance,
                feedbackHandling, Clock.systemUTC(), consume, limits);
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(positive(environment, "IDENTITY_CHANGE_MQ_CONNECTION_TIMEOUT_MS", 3000));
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
