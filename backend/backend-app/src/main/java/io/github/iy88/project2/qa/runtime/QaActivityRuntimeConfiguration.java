package io.github.iy88.project2.qa.runtime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires the shared project2.event route and shard count for question acceptance. */
@Configuration(proxyBeanMethods = false)
public class QaActivityRuntimeConfiguration {
    @Bean
    QaActivityTopology qaActivityTopology(Environment environment) {
        return new QaActivityTopology(shardCount(environment));
    }

    private static int shardCount(Environment environment) {
        String configured = environment.getProperty("QA_MQ_SHARD_COUNT");
        if (configured == null || configured.isBlank()) {
            return QaActivityTopology.DEFAULT_SHARD_COUNT;
        }
        try {
            return Integer.parseInt(configured.trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be an integer from 1 to 256",
                    invalid);
        }
    }
}
