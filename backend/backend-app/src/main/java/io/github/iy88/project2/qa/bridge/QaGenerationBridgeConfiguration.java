package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationWork;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Assembles the RAG pipeline and real generation work without requiring the session, attachment
 * or model execution slices to be present. Missing dependencies leave the bridge bean absent
 * instead of installing production stand-ins.
 */
@Configuration(proxyBeanMethods = false)
public class QaGenerationBridgeConfiguration {
    @Bean
    RagPipeline ragPipeline(ObjectProvider<EvidenceSearchPort> evidenceSearch,
            ObjectProvider<QaMediaPort> mediaPort, Environment env) {
        EvidenceSearchPort search = evidenceSearch.getIfAvailable();
        QaMediaPort media = mediaPort.getIfAvailable();
        if (search == null || media == null) {
            return null;
        }
        return new RagPipeline(search, media, new Utf8UpperBoundTokenCounter(
                QaGenerationBridgeSettings.imageBound(env)));
    }

    @Bean
    GenerationWork qaGenerationWork(ObjectProvider<RagPipeline> ragPipeline,
            ObjectProvider<QaPorts.QaReadPort> reads,
            ObjectProvider<QaPorts.DependencyAccess> dependencies,
            ObjectProvider<QaPorts.QaMutationPort> mutations,
            ObjectProvider<QaGenerationRepository> generations,
            ObjectProvider<QaModelCalls> modelCalls,
            ObjectProvider<GenerationProvider> providers,
            ObjectProvider<EmbeddingService> embeddings,
            ObjectProvider<StreamWriter> streams,
            ObjectProvider<StreamBatchPolicy> batchPolicies,
            ObjectProvider<PlatformTransactionManager> transactionManagers,
            Environment environment) {
        RagPipeline pipeline = ragPipeline.getIfAvailable();
        QaPorts.QaReadPort readPort = reads.getIfAvailable();
        QaPorts.DependencyAccess dependencyAccess = dependencies.getIfAvailable();
        QaPorts.QaMutationPort mutationPort = mutations.getIfAvailable();
        QaGenerationRepository repository = generations.getIfAvailable();
        QaModelCalls calls = modelCalls.getIfAvailable();
        GenerationProvider provider = providers.getIfAvailable();
        EmbeddingService embeddingService = embeddings.getIfAvailable();
        StreamWriter streamWriter = streams.getIfAvailable();
        StreamBatchPolicy batchPolicy = batchPolicies.getIfAvailable();
        PlatformTransactionManager transactionManager = transactionManagers.getIfAvailable();
        if (pipeline == null || readPort == null || dependencyAccess == null || mutationPort == null
                || repository == null || calls == null || provider == null || embeddingService == null
                || streamWriter == null || batchPolicy == null || transactionManager == null) {
            return null;
        }
        QaGenerationBridgeSettings settings = QaGenerationBridgeSettings.fromEnvironment(environment);
        TransactionRunner transactions = new SpringTransactionRunner(transactionManager);
        QaModelCallGateway gateway = new QaModelCallGateway(provider, calls, settings);
        QaStageProgression stages = new JpaStageProgression(transactions, repository, mutationPort);
        return new QaGenerationWork(pipeline, readPort, dependencyAccess, mutationPort, gateway,
                new EmbeddingServiceQueryEmbedding(embeddingService), streamWriter, batchPolicy,
                stages, transactions, settings, Clock.systemUTC());
    }
}
