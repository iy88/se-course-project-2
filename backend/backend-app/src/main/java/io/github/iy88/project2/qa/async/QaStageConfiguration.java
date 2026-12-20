package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.EmbeddingServiceQueryEmbedding;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Wires the asynchronous QA model-stage worker without installing missing-dependency stand-ins. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public class QaStageConfiguration {
    @Bean
    ModelStageHandler qaModelStageHandler(ObjectProvider<RagPipeline> ragPipelines,
            ObjectProvider<QaPorts.QaReadPort> reads, ObjectProvider<QaPorts.DependencyAccess> dependencies,
            ObjectProvider<QaPorts.QaMutationPort> mutations,
            ObjectProvider<QaGenerationRepository> generations,
            ObjectProvider<QaGenerationContextRepository> contexts,
            ObjectProvider<QaGenerationModelStageRepository> stageStore,
            ObjectProvider<QaModelCalls> modelCalls, ObjectProvider<GenerationProvider> providers,
            ObjectProvider<EmbeddingService> embeddings, ObjectProvider<EvidenceSearchPort> search,
            ObjectProvider<QaAnswerBasisReader> basisReaders, ObjectProvider<StreamWriter> streams, ObjectProvider<StreamBatchPolicy> batchPolicies,
            ObjectProvider<GenerationStreamPort> streamPorts, ObjectProvider<GenerationOutbox> outboxes,
            ObjectProvider<Clock> clocks, PlatformTransactionManager transactionManager,
            Environment environment) {
        RagPipeline pipeline = ragPipelines.getIfAvailable();
        QaPorts.QaReadPort readPort = reads.getIfAvailable();
        QaPorts.DependencyAccess dependencyAccess = dependencies.getIfAvailable();
        QaPorts.QaMutationPort mutationPort = mutations.getIfAvailable();
        QaGenerationRepository repository = generations.getIfAvailable();
        QaGenerationContextRepository contextRepository = contexts.getIfAvailable();
        QaGenerationModelStageRepository stages = stageStore.getIfAvailable();
        QaModelCalls calls = modelCalls.getIfAvailable();
        GenerationProvider provider = providers.getIfAvailable();
        EmbeddingService embedding = embeddings.getIfAvailable();
        EvidenceSearchPort evidenceSearch = search.getIfAvailable();
        QaAnswerBasisReader basisReader = basisReaders.getIfAvailable();
        StreamWriter streamWriter = streams.getIfAvailable();
        StreamBatchPolicy batchPolicy = batchPolicies.getIfAvailable();
        GenerationStreamPort streamPort = streamPorts.getIfAvailable();
        GenerationOutbox outbox = outboxes.getIfAvailable();
        if (java.util.stream.Stream.of(pipeline, readPort, dependencyAccess, mutationPort, repository,
                contextRepository, stages, calls, provider, embedding, evidenceSearch, streamWriter,
                batchPolicy, streamPort, outbox, basisReader).anyMatch(java.util.Objects::isNull)) {
            return null;
        }
        QaGenerationBridgeSettings settings = QaGenerationBridgeSettings.fromEnvironment(environment);
        TransactionRunner transactions = new SpringTransactionRunner(transactionManager);
        QaModelCallGateway gateway = new QaModelCallGateway(provider, calls, settings);
        QaQueryEmbedding queryEmbedding = new EmbeddingServiceQueryEmbedding(embedding);
        return new QaModelStageWorker(transactions, repository, contextRepository, stages, mutationPort,
                readPort, dependencyAccess, evidenceSearch, pipeline, queryEmbedding, gateway, streamWriter,
                batchPolicy, streamPort, outbox, settings, clocks.getIfAvailable(() -> Clock.systemUTC()),
                positiveInt(environment, "MODEL_MAX_ATTEMPTS", 1), Duration.ofSeconds(1), basisReader);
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
