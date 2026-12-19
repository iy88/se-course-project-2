package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;

import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires QA generation outbox publication, delivery, and timeout recovery. */
@Configuration(proxyBeanMethods = false)
class GenerationMessagingConfiguration {
    @Bean(destroyMethod = "close")
    GenerationMessaging generationMessaging(OutboxStore outbox, RuntimeStateStore runtime,
            QaGenerationTopology topology, Clock clock, Environment environment, DataSource dataSource,
            ObjectProvider<GenerationWorker> workers, ObjectProvider<ModelStageHandler> modelHandlers) {
        var publish = rabbit(environment, "RABBITMQ_PUBLISHER");
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        var consume = rabbit(environment, "RABBITMQ_CONSUMER");
        int confirmTimeout = positive(environment, "QA_GENERATION_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", 3000);
        var limits = new GenerationMessaging.Limits(
                environment.getProperty("QA_GENERATION_MQ_PUBLISH_BATCH", Integer.class, 20),
                environment.getProperty("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", Integer.class, 1),
                environment.getProperty("QA_GENERATION_MQ_CONSUMER_PREFETCH", Integer.class, 1),
                environment.getProperty("QA_GENERATION_RECOVERY_SCAN_LIMIT", Integer.class, 100));
        return new GenerationMessaging(outbox, runtime, topology, clock, publish, consume,
                Duration.ofMillis(confirmTimeout), limits, dataSource, workers.getIfAvailable(),
                modelHandlers.getIfAvailable());
    }

    private static CachingConnectionFactory rabbit(Environment environment, String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, role + "_USERNAME"));
        client.setPassword(required(environment, role + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(positive(environment, "QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS", 3000));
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
