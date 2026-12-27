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
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.lettuce.core.api.StatefulRedisConnection;

import jakarta.persistence.EntityManager;

import java.time.Clock;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class ModelExecutionConfiguration {
    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationProvider generationProvider(Environment env) {
        return new DashScopeGenerationProvider(env.getRequiredProperty("DASHSCOPE_BASE_URL"),
                env.getRequiredProperty("DASHSCOPE_API_KEY"),
                env.getRequiredProperty("MODEL_CALL_TIMEOUT_MS", Integer.class),
                env.getRequiredProperty("MODEL_CONNECT_TIMEOUT_MS", Integer.class),
                env.getRequiredProperty("MODEL_FIRST_RESPONSE_TIMEOUT_MS", Integer.class),
                env.getRequiredProperty("MODEL_STREAM_IDLE_TIMEOUT_MS", Integer.class));
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ModelTaskStore modelTaskStore(EntityManager entities) {
        return new JpaModelTaskStore(entities);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ModelTaskService modelTaskService(ModelTaskStore store, Clock clock, Environment env) {
        return new ModelTaskService(store, clock, timeout(env));
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ModelProviderLimiter modelProviderLimiter(StatefulRedisConnection<String, String> redis,
            Environment env, GenerationProvider provider, RedisAdmissionContinuity.Bootstrap bootstrap) {
        String namespace = env.getRequiredProperty("REDIS_NAMESPACE");
        if (namespace.isBlank()) {
            throw new IllegalArgumentException("REDIS_NAMESPACE must be configured");
        }
        var generation = new RedisModelProviderLimiter.Generation(
                env.getRequiredProperty("DASHSCOPE_GENERAL_MODEL").trim(),
                env.getRequiredProperty("MODEL_TOKENS_PER_MINUTE", Long.class),
                env.getRequiredProperty("MODEL_MAX_INFLIGHT", Integer.class),
                env.getRequiredProperty("MODEL_SEND_WINDOW_MS", Integer.class));
        var rerank = new RedisModelProviderLimiter.Rerank(
                env.getRequiredProperty("DASHSCOPE_RERANKER_MODEL").trim(),
                env.getRequiredProperty("RERANK_REQUESTS_PER_MINUTE", Integer.class),
                env.getRequiredProperty("RERANK_TOKENS_PER_MINUTE", Long.class),
                env.getRequiredProperty("RERANK_MAX_INFLIGHT", Integer.class),
                env.getRequiredProperty("RERANK_SEND_WINDOW_MS", Integer.class));
        var limiter = new RedisModelProviderLimiter(redis.sync(), namespace,
                env.getRequiredProperty("MODEL_QUOTA_GROUP"), provider.provider(), generation, rerank,
                lease(env).toMillis());
        limiter.initialize(bootstrap);
        return limiter;
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    QaModelCalls qaModelCalls(ModelAttemptStore attempts, ModelBudgetPort budget, Clock clock, Environment env,
            ModelTaskService tasks, ModelProviderLimiter limiter) {
        String group = env.getRequiredProperty("MODEL_QUOTA_GROUP");
        return new io.github.iy88.project2.model.TaskModelCalls(tasks,
                new QaModelCallService(attempts, budget, limiter, group, clock, timeout(env), lease(env),
                        Duration.ofMillis(env.getRequiredProperty("QA_GENERATION_DEADLINE_MS", Long.class))));
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    QaModelAttemptRecovery qaModelAttemptRecovery(QaModelCalls calls) {
        return new QaModelAttemptRecovery(calls);
    }

    private static Duration lease(Environment env) {
        long millis = env.getRequiredProperty("MODEL_EXECUTION_LEASE_MS", Long.class);
        if (millis <= 0) {
            throw new IllegalArgumentException("MODEL_EXECUTION_LEASE_MS must be positive");
        }
        return Duration.ofMillis(millis);
    }

    private static Duration timeout(Environment env) {
        return Duration.ofMillis(env.getRequiredProperty("MODEL_CALL_TIMEOUT_MS", Long.class));
    }
}
