package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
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
import java.util.ArrayList;
import java.util.List;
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
            ObjectProvider<MaterialSourcePorts> materials,
            ObjectProvider<QaAnswerBasisReader> basisReaders, ObjectProvider<StreamWriter> streams,
            ObjectProvider<StreamBatchPolicy> batchPolicies,
            ObjectProvider<GenerationStreamPort> streamPorts, ObjectProvider<GenerationOutbox> outboxes,
            ObjectProvider<QaModelCallGateway> gateways,
            ObjectProvider<QaPorts.LlmTracePort> tracePorts,
            ObjectProvider<QaPorts.OutputMessageStore> outputStores,
            ObjectProvider<Clock> clocks, PlatformTransactionManager transactionManager,
            Environment environment) {
        List<String> missing = new ArrayList<>();
        RagPipeline pipeline = required(ragPipelines, RagPipeline.class, missing);
        QaPorts.QaReadPort readPort = required(reads, QaPorts.QaReadPort.class, missing);
        QaPorts.DependencyAccess dependencyAccess =
                required(dependencies, QaPorts.DependencyAccess.class, missing);
        QaPorts.QaMutationPort mutationPort =
                required(mutations, QaPorts.QaMutationPort.class, missing);
        QaGenerationRepository repository = required(generations, QaGenerationRepository.class, missing);
        QaGenerationContextRepository contextRepository =
                required(contexts, QaGenerationContextRepository.class, missing);
        QaGenerationModelStageRepository stages =
                required(stageStore, QaGenerationModelStageRepository.class, missing);
        QaModelCalls calls = required(modelCalls, QaModelCalls.class, missing);
        GenerationProvider provider = required(providers, GenerationProvider.class, missing);
        EmbeddingService embedding = required(embeddings, EmbeddingService.class, missing);
        EvidenceSearchPort evidenceSearch = required(search, EvidenceSearchPort.class, missing);
        MaterialSourcePorts materialSources = required(materials, MaterialSourcePorts.class, missing);
        QaAnswerBasisReader basisReader =
                required(basisReaders, QaAnswerBasisReader.class, missing);
        StreamWriter streamWriter = required(streams, StreamWriter.class, missing);
        StreamBatchPolicy batchPolicy = required(batchPolicies, StreamBatchPolicy.class, missing);
        GenerationStreamPort streamPort = required(streamPorts, GenerationStreamPort.class, missing);
        GenerationOutbox outbox = required(outboxes, GenerationOutbox.class, missing);
        QaModelCallGateway gateway = required(gateways, QaModelCallGateway.class, missing);
        required(tracePorts, QaPorts.LlmTracePort.class, missing);
        required(outputStores, QaPorts.OutputMessageStore.class, missing);
        if (transactionManager == null) {
            missing.add(PlatformTransactionManager.class.getSimpleName());
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("QA worker role requires missing beans: "
                    + String.join(", ", missing));
        }
        return assemble(pipeline, readPort, dependencyAccess, mutationPort, repository,
                contextRepository, stages, calls, provider, embedding, evidenceSearch, streamWriter,
                batchPolicy, streamPort, outbox, gateway, clocks, transactionManager, environment,
                basisReader, materialSources);
    }

    private static <T> T required(ObjectProvider<T> provider, Class<T> type, List<String> missing) {
        T value = provider.getIfAvailable();
        if (value == null) {
            missing.add(type.getSimpleName());
        }
        return value;
    }

    private ModelStageHandler assemble(RagPipeline pipeline, QaPorts.QaReadPort readPort,
            QaPorts.DependencyAccess dependencyAccess, QaPorts.QaMutationPort mutationPort,
            QaGenerationRepository repository, QaGenerationContextRepository contextRepository,
            QaGenerationModelStageRepository stages, QaModelCalls calls, GenerationProvider provider,
            EmbeddingService embedding, EvidenceSearchPort evidenceSearch, StreamWriter streamWriter,
            StreamBatchPolicy batchPolicy, GenerationStreamPort streamPort, GenerationOutbox outbox,
            QaModelCallGateway gateway, ObjectProvider<Clock> clocks,
            PlatformTransactionManager transactionManager, Environment environment,
            QaAnswerBasisReader basisReader, MaterialSourcePorts materials) {
        QaGenerationBridgeSettings settings = QaGenerationBridgeSettings.fromEnvironment(environment);
        TransactionRunner transactions = new SpringTransactionRunner(transactionManager);
        QaQueryEmbedding queryEmbedding = new EmbeddingServiceQueryEmbedding(embedding);
        return new QaModelStageWorker(transactions, repository, contextRepository, stages, mutationPort,
                readPort, dependencyAccess, evidenceSearch, pipeline, queryEmbedding, gateway, streamWriter,
                batchPolicy, streamPort, outbox, settings, clocks.getIfAvailable(() -> Clock.systemUTC()),
                positiveInt(environment, "MODEL_MAX_ATTEMPTS", 1), Duration.ofSeconds(1), basisReader, materials);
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
