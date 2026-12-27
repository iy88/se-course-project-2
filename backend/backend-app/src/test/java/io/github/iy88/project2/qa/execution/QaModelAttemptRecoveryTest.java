package io.github.iy88.project2.qa.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.ModelAttemptStore;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class QaModelAttemptRecoveryTest {
    @Test
    void recoveryHintFinalizesAbandonedModelAttempts() {
        QaModelCalls calls = mock(QaModelCalls.class);
        when(calls.recoverExpired()).thenReturn(2);
        var recovery = new QaModelAttemptRecovery(calls);

        recovery.recoveryRequested(new RecoveryRequested(UUID.randomUUID()));

        verify(calls).recoverExpired();
        assertThat(recovery.recover()).isEqualTo(2);
    }

    @Test
    void recoveryHintDoesNotEscapeWorkerEventPublication() {
        QaModelCalls calls = mock(QaModelCalls.class);
        when(calls.recoverExpired()).thenThrow(new IllegalStateException("database unavailable"));
        var recovery = new QaModelAttemptRecovery(calls);

        assertThat(recovery.recover()).isZero();
    }

    @Test
    void modelExecutionAndRecoveryAreWiredOnlyOnTheWorkerRole() {
        new ApplicationContextRunner()
                .withUserConfiguration(ModelExecutionConfiguration.class)
                .withPropertyValues("APP_ROLE=api", "MODEL_QUOTA_GROUP=test")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(GenerationProvider.class);
                    assertThat(context).doesNotHaveBean(QaModelCalls.class);
                    assertThat(context).doesNotHaveBean(QaModelAttemptRecovery.class);
                });

        var runner = new ApplicationContextRunner()
                .withUserConfiguration(ModelExecutionConfiguration.class)
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(RedisAdmissionContinuity.Bootstrap.class, () -> mock(RedisAdmissionContinuity.Bootstrap.class))
                .withBean(StatefulRedisConnection.class, () -> mock(StatefulRedisConnection.class, RETURNS_DEEP_STUBS))
                .withBean(ModelAttemptStore.class, () -> mock(ModelAttemptStore.class))
                .withBean(ModelBudgetPort.class, () -> mock(ModelBudgetPort.class))
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues(
                        "MODEL_QUOTA_GROUP=test",
                        "DASHSCOPE_GENERAL_MODEL=qwen3.8-flash",
                        "DASHSCOPE_RERANKER_MODEL=qwen3.7-text-rerank",
                        "DASHSCOPE_BASE_URL=https://dashscope.aliyuncs.com/api/v1",
                        "DASHSCOPE_API_KEY=synthetic",
                        "MODEL_CALL_TIMEOUT_MS=5000",
                        "REDIS_NAMESPACE=project2:test",
                        "MODEL_CONNECT_TIMEOUT_MS=1000",
                        "MODEL_FIRST_RESPONSE_TIMEOUT_MS=1000",
                        "MODEL_STREAM_IDLE_TIMEOUT_MS=1000",
                        "MODEL_EXECUTION_LEASE_MS=60000",
                        "QA_GENERATION_DEADLINE_MS=180000",
                        "RERANK_REQUESTS_PER_MINUTE=20",
                        "RERANK_TOKENS_PER_MINUTE=2000",
                        "MODEL_SEND_WINDOW_MS=5000", "RERANK_SEND_WINDOW_MS=5000",
                        "RERANK_MAX_INFLIGHT=2",
                        "MODEL_TOKENS_PER_MINUTE=1000",
                        "MODEL_MAX_INFLIGHT=1");

        runner.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(GenerationProvider.class);
            assertThat(context).hasSingleBean(QaModelCalls.class);
            assertThat(context).hasSingleBean(QaModelAttemptRecovery.class);
        });
    }

    @Test
    void workerStartupFailsClosedWhenModelQuotaConfigurationIsMissing() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(ModelExecutionConfiguration.class)
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(RedisAdmissionContinuity.Bootstrap.class, () -> mock(RedisAdmissionContinuity.Bootstrap.class))
                .withBean(StatefulRedisConnection.class, () -> mock(StatefulRedisConnection.class, RETURNS_DEEP_STUBS))
                .withBean(ModelAttemptStore.class, () -> mock(ModelAttemptStore.class))
                .withBean(ModelBudgetPort.class, () -> mock(ModelBudgetPort.class))
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues(
                        "APP_ROLE=worker",
                        "DASHSCOPE_GENERAL_MODEL=qwen3.8-flash",
                        "DASHSCOPE_RERANKER_MODEL=qwen3.7-text-rerank",
                        "DASHSCOPE_BASE_URL=https://dashscope.aliyuncs.com/api/v1",
                        "DASHSCOPE_API_KEY=synthetic",
                        "MODEL_CALL_TIMEOUT_MS=5000",
                        "REDIS_NAMESPACE=project2:test",
                        "MODEL_CONNECT_TIMEOUT_MS=1000",
                        "MODEL_FIRST_RESPONSE_TIMEOUT_MS=1000",
                        "MODEL_STREAM_IDLE_TIMEOUT_MS=1000",
                        "MODEL_EXECUTION_LEASE_MS=60000",
                        "QA_GENERATION_DEADLINE_MS=180000",
                        "RERANK_REQUESTS_PER_MINUTE=20",
                        "RERANK_TOKENS_PER_MINUTE=2000",
                        "MODEL_SEND_WINDOW_MS=5000", "RERANK_SEND_WINDOW_MS=5000",
                        "RERANK_MAX_INFLIGHT=2",
                        "MODEL_TOKENS_PER_MINUTE=1000",
                        "MODEL_MAX_INFLIGHT=1");

        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootMessage(context.getStartupFailure())).contains("MODEL_QUOTA_GROUP");
        });
    }

    @Test
    void everyModelRequiresItsOwnExplicitLimits() {
        var properties = java.util.Map.of("MODEL_TOKENS_PER_MINUTE", "5000000", "MODEL_MAX_INFLIGHT", "16",
                "MODEL_SEND_WINDOW_MS", "5000", "RERANK_SEND_WINDOW_MS", "5000",
                "RERANK_REQUESTS_PER_MINUTE", "2400", "RERANK_TOKENS_PER_MINUTE", "7200000", "RERANK_MAX_INFLIGHT", "8");
        var config = new ModelExecutionConfiguration();
        for (String absent : properties.keySet()) {
            var env = new MockEnvironment().withProperty("REDIS_NAMESPACE", "test")
                    .withProperty("DASHSCOPE_GENERAL_MODEL", "generation")
                    .withProperty("DASHSCOPE_RERANKER_MODEL", "reranker");
            properties.forEach((key, value) -> {
                if (!key.equals(absent)) {
                    env.setProperty(key, value);
                }
            });
            assertThatThrownBy(() -> config.modelProviderLimiter(null, env, null, null))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining(absent);
            env.setProperty(absent, "");
            assertThatThrownBy(() -> config.modelProviderLimiter(null, env, null, null))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining(absent);
            env.setProperty(absent, "-1");
            assertThatThrownBy(() -> config.modelProviderLimiter(null, env, null, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void apiAndSchedulerRolesStartWithoutModelQuotaConfiguration() {
        for (String role : new String[] {"api", "scheduler"}) {
            new ApplicationContextRunner()
                    .withUserConfiguration(ModelExecutionConfiguration.class)
                    .withPropertyValues("APP_ROLE=" + role)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).doesNotHaveBean(GenerationProvider.class);
                        assertThat(context).doesNotHaveBean(QaModelCalls.class);
                        assertThat(context).doesNotHaveBean(ModelProviderLimiter.class);
                        assertThat(context).doesNotHaveBean(QaModelAttemptRecovery.class);
                    });
        }
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current != null && current.getCause() != null) {
            current = current.getCause();
        }
        return current == null ? "" : String.valueOf(current.getMessage());
    }
}
