package io.github.iy88.project2.qa.projection;

import io.github.iy88.project2.model.AnswerUsageReader;
import io.github.iy88.project2.model.JpaAnswerUsageReader;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.call.RetainedAnswer;
import io.github.iy88.project2.qa.rag.PathContextMeter;
import io.github.iy88.project2.qa.rag.PathContextReader;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Wires QA token usage and current-path context projections. Session and attachment slice ports
 * are optional so the application stays startable while those slices are absent; calls fail
 * closed as unavailable instead of reading foreign tables.
 */
@Configuration(proxyBeanMethods = false)
public class QaProjectionConfiguration {
    @Bean
    AnswerUsageReader answerUsageReader(EntityManager entities) {
        return new JpaAnswerUsageReader(entities);
    }

    @Bean
    QaPorts.UsageProjection qaUsageProjection(ObjectProvider<AnswerUsageReader> readers) {
        return new AnswerUsageProjection(readers.getIfAvailable());
    }

    @Bean
    QaPorts.ContextMeter qaContextMeter(Environment environment,
            ObjectProvider<PathContextReader> pathReaders, AnswerUsageReader usage, EntityManager entities) {
        var limits = QaGenerationBridgeSettings.modelLimits(environment);
        var thinking = QaGenerationBridgeSettings.thinkingLimits(environment, limits);
        return new PathContextMeter(pathReaders.getIfAvailable(), PathContextMeter.SYSTEM_PROMPT,
                thinking, limits, answerId -> {
                    var receipt = usage.generationReceipt(answerId);
                    if (receipt == null) {
                        return null;
                    }
                    var answer = RetainedAnswer.read(entities, receipt.callId(), answerId);
                    return answer == null ? null : receipt.contextTokens(answer.thinkingLevel());
                });
    }

    @Bean
    PathContextReader qaPathContextReader(ObjectProvider<QaPorts.QaReadPort> reads) {
        return (sessionId, orderedRefs) -> {
            QaPorts.QaReadPort read = reads.getIfAvailable();
            if (read == null) {
                throw new IllegalStateException("QA current-path read port is unavailable");
            }
            return read.readCurrentPath(sessionId, orderedRefs);
        };
    }
}
