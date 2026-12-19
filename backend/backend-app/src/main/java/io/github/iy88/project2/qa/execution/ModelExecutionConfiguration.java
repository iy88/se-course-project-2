package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.llm.DashScopeGenerationProvider;
import io.github.iy88.project2.model.JpaModelTaskStore;
import io.github.iy88.project2.model.ModelAttemptStore;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.model.ModelTaskService;
import io.github.iy88.project2.model.ModelTaskStore;
import io.github.iy88.project2.model.QaModelCallService;
import io.github.iy88.project2.model.QaModelCalls;
import io.lettuce.core.api.StatefulRedisConnection;

import jakarta.persistence.EntityManager;

import java.time.Clock;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "MODEL_QUOTA_GROUP")
class ModelExecutionConfiguration {
    @Bean
    GenerationProvider generationProvider(Environment env) {
        return new DashScopeGenerationProvider(env.getRequiredProperty("DASHSCOPE_BASE_URL"),
                env.getRequiredProperty("DASHSCOPE_API_KEY"),
                env.getRequiredProperty("MODEL_CALL_TIMEOUT_MS", Integer.class));
    }

    @Bean
    ModelTaskStore modelTaskStore(EntityManager entities) {
        return new JpaModelTaskStore(entities);
    }

    @Bean
    ModelTaskService modelTaskService(ModelTaskStore store, Clock clock, Environment env) {
        return new ModelTaskService(store, clock, timeout(env));
    }

    @Bean
    ModelProviderLimiter modelProviderLimiter(StatefulRedisConnection<String, String> redis,
            Environment env) {
        String namespace = env.getRequiredProperty("REDIS_NAMESPACE");
        if (namespace.isBlank()) {
            throw new IllegalArgumentException("REDIS_NAMESPACE must be configured");
        }
        return new RedisModelProviderLimiter(redis.sync(), namespace,
                env.getRequiredProperty("MODEL_QUOTA_GROUP"),
                env.getRequiredProperty("MODEL_REQUESTS_PER_MINUTE", Integer.class),
                env.getRequiredProperty("MODEL_TOKENS_PER_MINUTE", Long.class),
                env.getRequiredProperty("MODEL_MAX_INFLIGHT", Integer.class),
                env.getRequiredProperty("MODEL_CALL_TIMEOUT_MS", Long.class));
    }

    @Bean
    QaModelCalls qaModelCalls(ModelAttemptStore attempts, ModelBudgetPort budget, Clock clock, Environment env,
            ModelTaskService tasks, ModelProviderLimiter limiter) {
        String group = env.getRequiredProperty("MODEL_QUOTA_GROUP");
        return new io.github.iy88.project2.model.TaskModelCalls(tasks,
                new QaModelCallService(attempts, budget, limiter, group, clock, timeout(env)));
    }

    @Bean
    AttemptRecovery attemptRecovery(QaModelCalls calls) {
        return new AttemptRecovery(calls);
    }

    record AttemptRecovery(QaModelCalls calls) {
        @org.springframework.scheduling.annotation.Scheduled(
                fixedDelayString = "${QA_GENERATION_RECOVERY_SCAN_INTERVAL_MS:30000}")
        public void recover() {
            calls.recoverExpired();
        }
    }

    private static Duration timeout(Environment env) {
        return Duration.ofMillis(env.getRequiredProperty("MODEL_CALL_TIMEOUT_MS", Long.class));
    }
}
