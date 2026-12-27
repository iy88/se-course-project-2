package io.github.iy88.project2.generation;

import io.github.iy88.project2.llm.DashScopeGenerationProvider;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.generation.JpaGenerationOptionsReader;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Wires the model capability policy and the read-only frozen option reader. Only the verified
 * DashScope model accepts thinking levels, including the default for new requests.
 */
@Configuration(proxyBeanMethods = false)
public class QaGenerationOptionsConfiguration {
    @Bean
    QaGenerationOptions.Policy qaGenerationOptionsPolicy(Environment environment) {
        QaGenerationBridgeSettings settings = QaGenerationBridgeSettings.fromEnvironment(environment);
        String model = settings.generationModel();
        var capabilities = DashScopeGenerationProvider.VERIFIED_VISION_MODEL.equals(model)
                ? QaGenerationOptions.Policy.dashScopeVerified()
                : QaGenerationOptions.Policy.unverifiedModel();
        String version = settings.optionsVersion();
        return new QaGenerationOptions.Policy(version, capabilities.queryRewriteSupported(),
                capabilities.supportedThinkingLevels());
    }

    @Bean
    QaPorts.GenerationOptionsReader qaGenerationOptionsReader(QaGenerationRepository generations,
            QaGenerationOptions.Policy policy) {
        return new JpaGenerationOptionsReader(generations, policy);
    }
}
