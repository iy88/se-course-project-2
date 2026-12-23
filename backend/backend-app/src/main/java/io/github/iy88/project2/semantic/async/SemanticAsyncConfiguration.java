package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;
import io.github.iy88.project2.semantic.SemanticSettings;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
class SemanticAsyncConfiguration {
    @Bean
    SemanticTasks semanticTasks(EntityManager entities, OutboxStore outbox, RuntimeStateStore runtime,
            SemanticSettings settings, Clock clock) {
        return new SemanticTasks(entities, outbox, runtime, settings, clock);
    }

    @Bean
    SemanticEventOutbox semanticEventOutbox(OutboxStore outbox, RuntimeStateStore runtime, SemanticSettings settings) {
        return new SemanticEventOutbox(outbox, runtime, settings.enabled());
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
    @ConditionalOnProperty(name = "SEMANTIC_ENABLED", havingValue = "true", matchIfMissing = true)
    SchedulerOutboxRouteContributor semanticOutboxRoutes() {
        return SemanticTopology::outboxRoutes;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    @ConditionalOnProperty(name = "SEMANTIC_ENABLED", havingValue = "true", matchIfMissing = true)
    static class WorkerConfiguration {
        @Bean(destroyMethod = "close")
        SemanticMessaging semanticMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts,
                PlatformTransactionManager manager, SemanticTasks tasks, SemanticPageCalculator calculator,
                SemanticSettings settings, Clock clock, Environment environment) {
            var transactions = new SpringTransactionRunner(manager);
            var processing = new SemanticWorker(tasks, calculator, transactions, clock);
            var events = new SemanticEvents(runtime, receipts, transactions, tasks, clock);
            return new SemanticMessaging(rabbit(environment, settings.mqConnectionTimeoutMs()),
                    settings.workerConcurrency(), settings.executionAttemptTimeout(), processing, events);
        }

        private static CachingConnectionFactory rabbit(Environment environment, int timeoutMs) {
            var client = new com.rabbitmq.client.ConnectionFactory();
            client.setHost(environment.getRequiredProperty("RABBITMQ_HOST"));
            client.setPort(environment.getRequiredProperty("RABBITMQ_PORT", Integer.class));
            client.setVirtualHost(environment.getRequiredProperty("RABBITMQ_VHOST"));
            client.setUsername(environment.getRequiredProperty("RABBITMQ_CONSUMER_USERNAME"));
            client.setPassword(environment.getRequiredProperty("RABBITMQ_CONSUMER_PASSWORD"));
            client.setAutomaticRecoveryEnabled(false);
            client.setConnectionTimeout(timeoutMs);
            return new CachingConnectionFactory(client);
        }
    }
}
