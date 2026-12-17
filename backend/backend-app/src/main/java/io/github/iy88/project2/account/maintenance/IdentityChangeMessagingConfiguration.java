package io.github.iy88.project2.account.maintenance;

import io.github.iy88.project2.account.kernel.AccountIdentityChangeService;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;

import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires identity.changed Topic publication and the independent course/feedback consumers. */
@Configuration(proxyBeanMethods = false)
class IdentityChangeMessagingConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "RABBITMQ_HOST")
    IdentityChangeMessaging identityChangeMessaging(OutboxStore outbox, RuntimeStateStore runtime,
            ConsumerReceiptStore receipts, PlatformTransactionManager transactions,
            AccountIdentityChangeService changes, CourseMaintenanceService courseMaintenance,
            FeedbackHandling feedbackHandling, Environment environment, DataSource dataSource) {
        var publish = rabbit(environment, "RABBITMQ_PUBLISHER");
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        var consume = rabbit(environment, "RABBITMQ_CONSUMER");
        Duration confirmTimeout = Duration.ofMillis(positive(environment,
                "IDENTITY_CHANGE_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3000));
        var limits = new IdentityChangeMessaging.Limits(
                positive(environment, "IDENTITY_CHANGE_MQ_PUBLISH_BATCH", 20),
                positive(environment, "IDENTITY_CHANGE_MQ_COURSE_CONSUMER_CONCURRENCY", 1),
                positive(environment, "IDENTITY_CHANGE_MQ_COURSE_CONSUMER_PREFETCH", 1),
                positive(environment, "IDENTITY_CHANGE_MQ_FEEDBACK_CONSUMER_CONCURRENCY", 1),
                positive(environment, "IDENTITY_CHANGE_MQ_FEEDBACK_CONSUMER_PREFETCH", 1));
        TransactionRunner runner = new SpringTransactionRunner(transactions);
        return new IdentityChangeMessaging(outbox, runtime, receipts, runner, changes, courseMaintenance,
                feedbackHandling, Clock.systemUTC(), publish, consume, confirmTimeout, limits, dataSource);
    }

    private static CachingConnectionFactory rabbit(Environment environment, String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, role + "_USERNAME"));
        client.setPassword(required(environment, role + "_PASSWORD"));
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
