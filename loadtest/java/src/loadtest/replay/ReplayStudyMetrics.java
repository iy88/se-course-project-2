package loadtest.replay;

import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.contracts.course.ModelDispatchTiming;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import io.micrometer.core.instrument.distribution.HistogramSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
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
public class ReplayStudyMetrics {
    private static final String ACQUIRE = "hikaricp.connections.acquire";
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

    // Keep Spring Boot's existing Hikari tracker. Retain the entire run in its timer histogram.
    @Bean
    static MeterFilter studyAcquisitionPercentiles() {
        return new MeterFilter() {
            @Override
            public DistributionStatisticConfig configure(Meter.Id id, DistributionStatisticConfig config) {
                if (!ACQUIRE.equals(id.getName())) {
                    return config;
                }
                return DistributionStatisticConfig.builder()
                        .percentiles(0.95, 0.99).percentilePrecision(3).minimumExpectedValue(1.0)
                        .expiry(Duration.ofHours(1)).bufferLength(1).build().merge(config);
            }
        };
    }

    public void start(ApplicationContext context, Path directory) throws IOException {
        Environment env = context.getEnvironment();
        String instance = env.getRequiredProperty("project2.instance");
        if (!instance.matches("(api|worker|scheduler)-[1-9][0-9]*")) {
            throw new IllegalArgumentException("Invalid study instance");
        }
        var registry = context.getBean(MeterRegistry.class);
        Timer timer = registry.get(ACQUIRE).timer();
        Counter timeouts = registry.get("hikaricp.connections.timeout").counter();
        if (instance.startsWith("worker-")) {
            var limits = new TreeMap<String, Long>();
            for (String key : List.of("MODEL_TOKENS_PER_MINUTE", "MODEL_MAX_INFLIGHT",
                    "MODEL_CONNECT_TIMEOUT_MS", "MODEL_FIRST_RESPONSE_TIMEOUT_MS",
                    "MODEL_STREAM_IDLE_TIMEOUT_MS", "MODEL_EXECUTION_LEASE_MS",
                    "MODEL_SEND_WINDOW_MS", "RERANK_SEND_WINDOW_MS", "EMBEDDING_SEND_WINDOW_MS",
                    "RERANK_REQUESTS_PER_MINUTE", "RERANK_TOKENS_PER_MINUTE",
                    "RERANK_MAX_INFLIGHT", "QA_GENERATION_MQ_CONSUMER_CONCURRENCY",
                    "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY", "QA_GENERATION_MQ_CONSUMER_PREFETCH",
                    "EMBEDDING_REQUESTS_PER_MINUTE",
                    "EMBEDDING_INPUT_UNITS_PER_MINUTE", "EMBEDDING_MAX_IN_FLIGHT", "EMBEDDING_CALL_TIMEOUT_MS")) {
                limits.put(key, env.getRequiredProperty(key, Long.class));
            }
            Files.writeString(directory.resolve("study-profile-" + instance + ".json"),
                    JsonMapper.builder().build().writeValueAsString(limits), StandardOpenOption.CREATE_NEW);
        }
        if ("worker-1".equals(instance)) {
            var topology = context.getBean(QaGenerationTopology.class);
            Thread.ofVirtual().name("loadtest-queue-probe").start(() -> sampleQueues(env, topology, directory));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> save(directory, instance, timer, timeouts)));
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

    static Map<String, Long> poolSummary(Timer timer, Counter timeouts) {
        HistogramSnapshot snapshot = timer.takeSnapshot();
        return Map.of("count", snapshot.count(), "timeouts", (long) timeouts.count(),
                "p95_us", micros(snapshot, 0.95), "p99_us", micros(snapshot, 0.99),
                "max_us", Math.round(snapshot.max(TimeUnit.MICROSECONDS)));
    }

    private static long micros(HistogramSnapshot snapshot, double percentile) {
        for (var item : snapshot.percentileValues()) {
            if (item.percentile() == percentile) {
                return Math.round(item.value(TimeUnit.MICROSECONDS));
            }
        }
        throw new IllegalStateException("Missing Hikari acquisition percentile");
    }

    private void save(Path directory, String instance, Timer timer, Counter timeouts) {
        try {
            var mapper = JsonMapper.builder().build();
            Files.writeString(directory.resolve("study-dispatch-" + instance + ".json"),
                    mapper.writeValueAsString(ModelDispatchTiming.snapshot()), StandardOpenOption.CREATE_NEW);
            Files.writeString(directory.resolve("study-pool-" + instance + ".json"),
                    mapper.writeValueAsString(poolSummary(timer, timeouts)), StandardOpenOption.CREATE_NEW);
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
