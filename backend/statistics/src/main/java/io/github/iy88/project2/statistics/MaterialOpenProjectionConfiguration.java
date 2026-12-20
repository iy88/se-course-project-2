package io.github.iy88.project2.statistics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Managed worker-role executor for coalesced material-open projection wakes. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class MaterialOpenProjectionConfiguration {
    static final String EXECUTOR_BEAN = "materialOpenProjectionExecutor";

    @Bean(name = EXECUTOR_BEAN)
    ThreadPoolTaskExecutor materialOpenProjectionExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        // The worker keeps at most one task active and one continuation queued.
        executor.setQueueCapacity(1);
        executor.setThreadNamePrefix("material-open-projection-");
        return executor;
    }
}
