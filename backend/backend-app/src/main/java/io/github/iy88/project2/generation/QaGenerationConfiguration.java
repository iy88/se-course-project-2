package io.github.iy88.project2.generation;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationIntake;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.JpaFrozenGenerationReader;
import io.github.iy88.project2.qa.generation.QaStagePayloadCleanup;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Shared QA generation topology, intake and outbox wiring. */
@Configuration(proxyBeanMethods = false)
public class QaGenerationConfiguration {
    @Bean
    QaGenerationTopology qaGenerationTopology(Environment environment) {
        int shards = environment.getProperty("QA_MQ_SHARD_COUNT", Integer.class, 1);
        if (shards < 1) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be positive");
        }
        return new QaGenerationTopology(shards);
    }

    @Bean
    SchedulerOutboxRouteContributor qaGenerationOutboxRoutes(QaGenerationTopology topology) {
        return new QaGenerationOutboxRouteContributor(topology);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    QaPorts.ActivityRouter qaActivityRouter(QaGenerationTopology topology) {
        return new QaActivityRouter(topology);
    }

    @Bean
    GenerationOutbox generationOutbox(RuntimeStateStore runtime, OutboxStore outbox,
            QaGenerationTopology topology) {
        return new GenerationOutbox(runtime, outbox, topology);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
    GenerationIntake generationIntake(QaGenerationRepository generations,
            QaGenerationContextRepository contexts, GenerationOutbox outbox,
            ObjectProvider<QaGenerationOptions.Policy> optionsPolicies) {
        return new GenerationIntake(generations, contexts, outbox, Clock.systemUTC(),
                optionsPolicies.getIfAvailable(QaGenerationOptions.Policy::providerDefaultOnly));
    }

    @Bean
    QaPorts.FrozenGenerationReader qaFrozenGenerationReader(QaGenerationRepository generations,
            QaGenerationContextRepository contexts) {
        return new JpaFrozenGenerationReader(generations, contexts);
    }

    @Bean
    QaStagePayloadCleanup qaStagePayloadCleanup(QaGenerationRepository generations,
            QaGenerationModelStageRepository stages) {
        return new QaStagePayloadCleanup(generations, stages);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationStreamPort generationStreamPort(ObjectProvider<StreamWriter> writers,
            QaGenerationRepository generations, ObjectProvider<QaPorts.QaMutationPort> mutations,
            ObjectProvider<QaPorts.ContentReader> content,
            ObjectProvider<QaPorts.UsageProjection> usage, GenerationCompletionReceipt.Reader receipts,
            ObjectProvider<QaPorts.ContextMeter> contextMeters,
            ObjectProvider<QaGenerationContextRepository> contexts,
            ObjectProvider<QaPorts.LlmTracePort> traces) {
        StreamWriter writer = require(writers.getIfAvailable(), "StreamWriter");
        QaPorts.QaMutationPort mutationPort =
                require(mutations.getIfAvailable(), "QaMutationPort");
        QaPorts.ContentReader contentReader = require(content.getIfAvailable(), "ContentReader");
        QaPorts.UsageProjection usageProjection = require(usage.getIfAvailable(), "UsageProjection");
        QaPorts.ContextMeter contextMeter = require(contextMeters.getIfAvailable(), "ContextMeter");
        QaGenerationContextRepository contextRepository =
                require(contexts.getIfAvailable(), "QaGenerationContextRepository");
        return new StreamWriterTerminalAdapter(writer, generations, mutationPort, contentReader,
                usageProjection, receipts, contextMeter, contextRepository,
                traces.getIfAvailable());
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationWorker generationWorker(ObjectProvider<TransactionRunner> transactions,
            QaGenerationRepository generations, QaGenerationContextRepository contexts,
            QaGenerationModelStageRepository modelStages, GenerationOutbox outbox,
            ObjectProvider<QaPorts.QaMutationPort> mutations,
            ObjectProvider<GenerationStreamPort> stream,
            ObjectProvider<Clock> clock, Environment environment) {
        TransactionRunner runner = require(transactions.getIfAvailable(), "TransactionRunner");
        QaPorts.QaMutationPort mutationPort =
                require(mutations.getIfAvailable(), "QaMutationPort");
        GenerationStreamPort streamPort = require(stream.getIfAvailable(), "GenerationStreamPort");
        return new GenerationWorker(runner, generations, contexts, modelStages, outbox, mutationPort,
                streamPort, clock.getIfAvailable(() -> Clock.systemUTC()),
                Duration.ofMillis(positiveLong(environment, "QA_GENERATION_DEADLINE_MS", 120_000L)),
                Duration.ofSeconds(1),
                positiveInt(environment, "MODEL_MAX_ATTEMPTS", 1));
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationTimeoutScanner generationTimeoutScanner(ObjectProvider<GenerationWorker> worker) {
        GenerationWorker available = require(worker.getIfAvailable(), "GenerationWorker");
        return new GenerationTimeoutScanner(available);
    }

    private static <T> T require(T value, String name) {
        if (value == null) {
            throw new IllegalStateException("QA worker role requires bean " + name);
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
