package io.github.iy88.project2.stream;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.QaGenerationStreamCallback;
import io.github.iy88.project2.qa.stream.AfterCommitStreamWake;
import io.github.iy88.project2.qa.stream.GenerationStreamCallback;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.JpaContentReader;
import io.github.iy88.project2.qa.stream.JpaAnswerBasisRepository;
import io.github.iy88.project2.qa.stream.JpaOutputMessageStore;
import io.github.iy88.project2.qa.stream.JpaQaEventPort;
import io.github.iy88.project2.qa.stream.JpaStreamReader;
import io.github.iy88.project2.qa.stream.JpaStreamWriter;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamReader;
import io.github.iy88.project2.qa.stream.StreamRepository;
import io.github.iy88.project2.qa.stream.StreamRetentionService;
import io.github.iy88.project2.qa.stream.StreamWakePublisher;
import io.github.iy88.project2.qa.stream.StreamWriter;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Wiring for QA stream persistence, Redis wake/leases, and QA-03 SSE delivery. */
@Configuration(proxyBeanMethods = false)
public class StreamConfiguration {
    @Bean
    StreamPayloadCodec streamPayloadCodec() {
        return new StreamPayloadCodec();
    }

    @Bean
    StreamRepository streamRepository(EntityManager em) {
        return new StreamRepository(em);
    }

    @Bean
    StreamReader streamReader(StreamRepository repository) {
        return new JpaStreamReader(repository, 1000, new StreamPayloadCodec());
    }

    @Bean
    JpaAnswerBasisRepository qaAnswerBasisRepository(EntityManager em, StreamPayloadCodec codec) {
        return new JpaAnswerBasisRepository(em, codec);
    }

    @Bean
    JpaContentReader qaContentReader(EntityManager em, JpaAnswerBasisRepository basis,
            MaterialSourcePorts materials) {
        return new JpaContentReader(em, basis, materials);
    }

    @Bean
    JpaOutputMessageStore qaOutputMessageStore(EntityManager em) {
        return new JpaOutputMessageStore(em);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    SseSettings sseSettings(Environment environment) {
        return new SseSettings(
                Duration.ofSeconds(positiveLong(environment, "QA_SSE_HEARTBEAT_SECONDS", 15L)),
                Duration.ofSeconds(positiveLong(environment, "QA_SSE_LEASE_SECONDS", 60L)),
                positiveInt(environment, "QA_SSE_MAX_CONNECTIONS_PER_ACCOUNT", 4),
                positiveInt(environment, "QA_SSE_MAX_PENDING_BYTES", 512 * 1024),
                positiveInt(environment, "QA_SSE_CATCHUP_LIMIT", 100),
                Duration.ofSeconds(1));
    }

    @Bean
    StreamBatchPolicy streamBatchPolicy(Environment environment) {
        return new StreamBatchPolicy(
                positiveInt(environment, "QA_STREAM_BATCH_MAX_MS", 100),
                positiveInt(environment, "QA_STREAM_BATCH_MAX_BYTES", 8 * 1024),
                positiveInt(environment, "QA_STREAM_BATCH_MAX_ITEMS", 32));
    }

    @Bean
    InMemoryStreamWakeHub streamWakeHub() {
        return new InMemoryStreamWakeHub();
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    QaPorts.StreamLeasePort streamLeasePort(StatefulRedisConnection<String, String> connection,
            Environment environment) {
        return new RedisStreamLeaseStore(connection, namespace(environment));
    }

    @Bean
    StreamWakePublisher streamWakePublisher(StatefulRedisConnection<String, String> connection,
            InMemoryStreamWakeHub hub, Environment environment) {
        return new RedisStreamWakePublisher(connection, namespace(environment), hub);
    }

    @Bean
    AfterCommitStreamWake afterCommitStreamWake(StreamWakePublisher publisher) {
        return new AfterCommitStreamWake(publisher);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    RedisStreamWakeSubscriber streamWakeSubscriber(RedisClient client, InMemoryStreamWakeHub hub,
            Environment environment) {
        return new RedisStreamWakeSubscriber(client, namespace(environment), hub);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationStreamCallback generationStreamCallback(ObjectProvider<QaGenerationRepository> generations,
            GenerationCompletionReceipt.Reader receipts) {
        QaGenerationRepository repository = generations.getIfAvailable();
        return repository == null ? null : new QaGenerationStreamCallback(repository, receipts);
    }

    @Bean
    QaPorts.QaEventPort qaEventPort(ObjectProvider<QaPorts.QaMutationPort> mutations,
            StreamRepository repository, StreamPayloadCodec codec, AfterCommitStreamWake wake) {
        return new JpaQaEventPort(() -> mutations.getObject(), repository, codec, wake,
                Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    StreamWriter streamWriter(ObjectProvider<QaPorts.QaMutationPort> mutations,
            ObjectProvider<GenerationStreamCallback> callbacks,
            ObjectProvider<QaPorts.QaEventPort> events, StreamRepository repository,
            PlatformTransactionManager transactionManager, JpaOutputMessageStore output) {
        QaPorts.QaMutationPort mutation = mutations.getIfAvailable();
        GenerationStreamCallback callback = callbacks.getIfAvailable();
        QaPorts.QaEventPort eventPort = events.getIfAvailable();
        if (mutation == null || callback == null || eventPort == null) {
            return null;
        }
        return new JpaStreamWriter(mutation, callback, eventPort, repository,
                new TransactionTemplate(transactionManager), Clock.systemUTC(), output);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
    StreamRetentionService qaStreamRetentionService(StreamRepository repository,
            PlatformTransactionManager transactionManager, Environment environment) {
        return new StreamRetentionService(repository,
                new TransactionTemplate(transactionManager), Clock.systemUTC(),
                Duration.ofSeconds(positiveLong(environment,
                        "QA_STREAM_EVENT_RETENTION_SECONDS", 86400L)),
                16, 100);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    SseSubscriptionService sseSubscriptionService(ObjectProvider<QaPorts.QaReadPort> reads,
            StreamReader stream, InMemoryStreamWakeHub hub, QaPorts.StreamLeasePort leases,
            StreamPayloadCodec codec, SseSettings settings) {
        return new SseSubscriptionService(() -> reads.getObject(), stream, hub, leases,
                UUID.randomUUID(), settings, codec, Clock.systemUTC());
    }

    private static String namespace(Environment environment) {
        String value = environment.getProperty("REDIS_NAMESPACE");
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("REDIS_NAMESPACE must be configured");
        }
        return value;
    }

    private static int positiveInt(Environment environment, String key, int fallback) {
        long value = positiveLong(environment, key, fallback);
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " is too large");
        }
        return (int) value;
    }

    private static long positiveLong(Environment environment, String key, long fallback) {
        String raw = environment.getProperty(key);
        long value = fallback;
        if (raw != null && !raw.isBlank()) {
            try {
                value = Long.parseLong(raw.trim());
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException(key + " must be an integer", failure);
            }
        }
        if (value < 1) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return value;
    }
}
