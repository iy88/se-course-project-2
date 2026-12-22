package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/** Production worker assembly for the L trace slice and its explicitly traced model gateway. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public class QaCallConfiguration {
    @Bean
    QaLlmTrace qaLlmTrace(EntityManager entities, ObjectProvider<Clock> clocks) {
        Clock clock = clocks.getIfAvailable(() -> Clock.systemUTC());
        return new JpaQaLlmTrace(entities, new JpaLlmCallMetadataSource(entities), clock);
    }

    @Bean
    QaModelCallGateway qaModelCallGateway(GenerationProvider provider, QaModelCalls modelCalls,
            QaLlmTrace trace, PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clocks, Environment environment) {
        TransactionRunner runner = new SpringTransactionRunner(transactionManager);
        Clock clock = clocks.getIfAvailable(() -> Clock.systemUTC());
        return new QaModelCallGateway(provider, modelCalls,
                QaGenerationBridgeSettings.fromEnvironment(environment),
                GenerationProvider.ThinkingOptions.NONE, trace, runner, clock);
    }
}
