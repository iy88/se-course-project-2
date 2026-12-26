package io.github.iy88.project2.qa.messaging;

import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Worker-role wiring for QA generation delivery and recovery hints. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class GenerationMessagingConfiguration {
    @Bean(destroyMethod = "close")
    GenerationMessaging generationMessaging(RuntimeStateStore runtime, QaGenerationTopology topology,
            Environment environment, ObjectProvider<GenerationWorker> workers,
            ObjectProvider<ModelStageHandler> modelHandlers, ObjectProvider<QaTitleWorker> titleWorkers) {
        var consume = rabbit(environment);
        int concurrency = positive(environment, "QA_GENERATION_MQ_CONSUMER_CONCURRENCY", 1);
        var limits = new GenerationMessaging.Limits(concurrency,
                positive(environment, "QA_GENERATION_MQ_CONSUMER_PREFETCH", 1),
                positive(environment, "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", concurrency));
        GenerationWorker worker = workers.getIfAvailable();
        ModelStageHandler modelHandler = modelHandlers.getIfAvailable();
        QaTitleWorker titleWorker = titleWorkers.getIfAvailable();
        if (worker == null || modelHandler == null || titleWorker == null) {
            throw new IllegalStateException(
                    "QA worker role requires GenerationWorker, ModelStageHandler and QaTitleWorker");
        }
        return new GenerationMessaging(runtime, topology, consume, limits, worker, modelHandler, titleWorker);
    }

    @Bean
    QaGenerationRecovery qaGenerationRecovery(ObjectProvider<GenerationTimeoutScanner> scanners,
            QaTitleWorker titleWorker, Environment environment) {
        GenerationTimeoutScanner scanner = scanners.getIfAvailable();
        if (scanner == null) {
            throw new IllegalStateException("QA worker role requires GenerationTimeoutScanner");
        }
        return new QaGenerationRecovery(scanner, titleWorker,
                bounded(environment, "QA_GENERATION_RECOVERY_SCAN_LIMIT", 100, 1000));
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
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

    private static int bounded(Environment environment, String key, int fallback, int maximum) {
        int value = positive(environment, key, fallback);
        if (value > maximum) {
            throw new IllegalArgumentException(key + " must not exceed " + maximum);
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
