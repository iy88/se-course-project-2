package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Assembles the retrieval pipeline used by the asynchronous QA stage workers without installing
 * stand-ins for missing session, attachment or model execution slices.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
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
}
