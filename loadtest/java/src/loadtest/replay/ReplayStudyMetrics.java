package loadtest.replay;

import com.rabbitmq.client.ConnectionFactory;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.IMetricsTracker;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.HdrHistogram.ConcurrentHistogram;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

/** Installed only for --model-study. No polling inside a request or a business transaction. */
@Configuration(proxyBeanMethods = false)
public class ReplayStudyMetrics implements IMetricsTracker {
    private final ConcurrentHistogram acquireMicros = new ConcurrentHistogram(3);
    private final LongAdder timeouts = new LongAdder();
    private final Map<UUID, Long> deliveries = new ConcurrentHashMap<>();
    private final Map<String, Long> readyPeaks = new ConcurrentHashMap<>();
    private final Map<String, Integer> consumers = new ConcurrentHashMap<>();
    private final LongAdder samples = new LongAdder();
    private volatile boolean probeFailed;

    @Bean
    @Primary
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ModelStageHandler timedStageHandler(@Qualifier("qaModelStageHandler") ModelStageHandler original) {
        return new ModelStageHandler() {
            @Override
            public void processModel(String route, GenerationPayloads.ModelTask task) {
                var now = Instant.now();
                deliveries.putIfAbsent(task.taskId(), now.getEpochSecond() * 1_000_000 + now.getNano() / 1000);
                original.processModel(route, task);
            }

            @Override
            public void processCompleted(GenerationPayloads.ModelCompleted completed) {
                original.processCompleted(completed);
            }
        };
    }

    @Override
    public void recordConnectionAcquiredNanos(long nanos) {
        acquireMicros.recordValue(nanos / 1000);
    }

    @Override
    public void recordConnectionTimeout() {
        timeouts.increment();
    }

    public void start(ApplicationContext context, Path directory) throws IOException {
        Environment env = context.getEnvironment();
        String instance = env.getRequiredProperty("project2.instance");
        if (!instance.matches("(api|worker|scheduler)-[1-9][0-9]*")) {
            throw new IllegalArgumentException("Invalid study instance");
        }
        context.getBean(HikariDataSource.class).setMetricsTrackerFactory((name, pool) -> this);
        if ("worker-1".equals(instance)) {
            var limits = new TreeMap<String, Long>();
            for (String key : List.of("MODEL_REQUESTS_PER_MINUTE", "MODEL_TOKENS_PER_MINUTE", "MODEL_MAX_INFLIGHT",
                    "LOADTEST_RERANK_REQUESTS_PER_MINUTE", "LOADTEST_RERANK_TOKENS_PER_MINUTE",
                    "LOADTEST_RERANK_MAX_INFLIGHT", "QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
                    "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", "EMBEDDING_REQUESTS_PER_MINUTE",
                    "EMBEDDING_INPUT_UNITS_PER_MINUTE", "EMBEDDING_MAX_IN_FLIGHT", "EMBEDDING_CALL_TIMEOUT_MS")) {
                limits.put(key, env.getRequiredProperty(key, Long.class));
            }
            Files.writeString(directory.resolve("study-profile.json"),
                    JsonMapper.builder().build().writeValueAsString(limits), StandardOpenOption.CREATE_NEW);
            var topology = context.getBean(QaGenerationTopology.class);
            Thread.ofVirtual().name("loadtest-queue-probe").start(() -> sampleQueues(env, topology, directory));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> save(directory, instance)));
    }

    private void sampleQueues(Environment env, QaGenerationTopology topology, Path directory) {
        try {
            while (!Files.exists(directory.resolve("measurement.start"))) {
                Thread.sleep(200);
            }
            // Use the run's consumer on a separate connection. Passive declarations cannot create queues,
            // take deliveries or acknowledge them. Ready counts exclude unacknowledged messages.
            var factory = new ConnectionFactory();
            factory.setHost(env.getRequiredProperty("RABBITMQ_HOST"));
            factory.setPort(env.getRequiredProperty("RABBITMQ_PORT", Integer.class));
            factory.setVirtualHost(env.getRequiredProperty("RABBITMQ_VHOST"));
            factory.setUsername(env.getRequiredProperty("RABBITMQ_CONSUMER_USERNAME"));
            factory.setPassword(env.getRequiredProperty("RABBITMQ_CONSUMER_PASSWORD"));
            factory.setAutomaticRecoveryEnabled(false);
            factory.setConnectionTimeout(3000);
            try (var connection = factory.newConnection(); var channel = connection.createChannel()) {
                while (!Thread.currentThread().isInterrupted()) {
                    for (String route : QaGenerationTopology.TASK_ROUTES) {
                        var queue = channel.queueDeclarePassive(topology.taskQueue(route, 0));
                        readyPeaks.merge(route, (long) queue.getMessageCount(), Long::max);
                        consumers.merge(route, queue.getConsumerCount(), Integer::max);
                    }
                    samples.increment();
                    Thread.sleep(1000);
                }
            }
        } catch (Exception unavailable) {
            probeFailed = true;
        }
    }

    Map<String, Long> poolSummary() {
        return Map.of("count", acquireMicros.getTotalCount(), "timeouts", timeouts.sum(),
                "p95_us", acquireMicros.getValueAtPercentile(95), "p99_us", acquireMicros.getValueAtPercentile(99),
                "max_us", acquireMicros.getMaxValue());
    }

    private void save(Path directory, String instance) {
        try {
            var mapper = JsonMapper.builder().build();
            Files.writeString(directory.resolve("study-pool-" + instance + ".json"),
                    mapper.writeValueAsString(poolSummary()), StandardOpenOption.CREATE_NEW);
            if (instance.startsWith("worker-")) {
                Files.writeString(directory.resolve("study-tasks-" + instance + ".json"),
                        mapper.writeValueAsString(deliveries), StandardOpenOption.CREATE_NEW);
            }
            if ("worker-1".equals(instance)) {
                Files.writeString(directory.resolve("study-queues.json"), mapper.writeValueAsString(
                        Map.of("samples", samples.sum(), "failed", probeFailed,
                                "peak_ready", readyPeaks, "max_consumers", consumers)), StandardOpenOption.CREATE_NEW);
            }
        } catch (IOException failure) {
            System.err.println("Failed to write model study samples");
        }
    }
}
