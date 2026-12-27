package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.index.GenerationRollover;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexWorkScheduler;
import io.github.iy88.project2.search.index.IndexWorker;
import io.github.iy88.project2.search.query.SearchSnapshotStore;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.persistence.EntityManager;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

class SearchInfrastructureConfigurationTest {
    private static final String[] SETTINGS = {
        "DASHSCOPE_BASE_URL=https://dashscope.aliyuncs.com/api/v1", "DASHSCOPE_API_KEY=synthetic",
        "DASHSCOPE_EMBEDDING_MODEL=synthetic", "ELASTICSEARCH_INDEX_PREFIX=rag-chunks-gtest-",
        "EMBEDDING_DIMENSIONS=3", "EMBEDDING_CALL_TIMEOUT_MS=500", "EMBEDDING_SEND_WINDOW_MS=5000", "EMBEDDING_QUOTA_GROUP=test",
        "EMBEDDING_REQUESTS_PER_MINUTE=10", "EMBEDDING_INPUT_UNITS_PER_MINUTE=1000",
        "EMBEDDING_MAX_IN_FLIGHT=1", "REDIS_NAMESPACE=project2:test"
    };

    @Test
    void startsEmbeddingWithExplicitConfiguration() {
        context(SETTINGS).run(application -> {
            assertThat(application).hasSingleBean(EmbeddingService.class);
            assertThat(application).hasSingleBean(SearchSnapshotStore.class);
            assertThat(application.getBean(ModelUsagePort.DailyAnalytics.class))
                    .isSameAs(application.getBean(ModelUsagePort.class));
        });
    }

    @Test
    void workerRecoveryAndIndexingBeansExistOnlyInTheWorkerRole() {
        context(SETTINGS).withPropertyValues("APP_ROLE=worker").run(application -> {
            assertThat(application).hasSingleBean(IndexWorkScheduler.class);
            assertThat(application).hasSingleBean(IndexWorker.class);
            assertThat(application).hasSingleBean(GenerationRollover.class);
            assertThat(application).hasSingleBean(EmbeddingReservationRecovery.class);
            assertThat(application).hasSingleBean(IndexExecutionStore.class);
        });
        context(SETTINGS).withPropertyValues("APP_ROLE=api").run(application -> {
            assertThat(application).doesNotHaveBean(IndexWorkScheduler.class);
            assertThat(application).doesNotHaveBean(IndexWorker.class);
            assertThat(application).doesNotHaveBean(GenerationRollover.class);
            assertThat(application).doesNotHaveBean(EmbeddingReservationRecovery.class);
            assertThat(application).hasSingleBean(IndexExecutionStore.class);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"DASHSCOPE_API_KEY", "EMBEDDING_QUOTA_GROUP", "EMBEDDING_REQUESTS_PER_MINUTE",
        "EMBEDDING_INPUT_UNITS_PER_MINUTE", "EMBEDDING_MAX_IN_FLIGHT", "EMBEDDING_SEND_WINDOW_MS", "EMBEDDING_CALL_TIMEOUT_MS"})
    void refusesStartupWhenRequiredSettingsAreMissingOrBlank(String key) {
        var remaining = Arrays.stream(SETTINGS).filter(setting -> !setting.startsWith(key + "="))
                .toArray(String[]::new);
        context(remaining).run(application -> assertThat(application).hasFailed()
                .getFailure().hasStackTraceContaining(key + " must be configured"));
        context(remaining).withPropertyValues(key + "=").run(application -> assertThat(application).hasFailed()
                .getFailure().hasStackTraceContaining(key + " must be configured"));
    }

    @Test
    void refusesVectorDispatchOrRecoveryWithoutAccountBudget() {
        for (String role : new String[] {"worker", "api"}) {
            withoutBudget(SETTINGS).withPropertyValues("APP_ROLE=" + role)
                    .run(application -> assertThat(application).hasFailed()
                            .getFailure().hasStackTraceContaining("ModelBudgetPort"));
        }
    }

    private static ApplicationContextRunner context(String... settings) {
        return withoutBudget(settings).withBean(ModelBudgetPort.class, () -> mock(ModelBudgetPort.class));
    }

    private static ApplicationContextRunner withoutBudget(String... settings) {
        return new ApplicationContextRunner()
                .withUserConfiguration(SearchInfrastructureConfiguration.class)
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(SearchProjection.class, () -> mock(SearchProjection.class))
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(RuntimeStateStore.class, () -> mock(RuntimeStateStore.class))
                .withBean(CoursePorts.class, () -> mock(CoursePorts.class))
                .withBean(SemanticCourseCatalogPort.class, () -> mock(SemanticCourseCatalogPort.class))
                .withBean(MaterialPorts.class, () -> mock(MaterialPorts.class))
                .withBean(LearningPorts.CourseCounts.class, () -> mock(LearningPorts.CourseCounts.class))
                .withBean(RedisAdmissionContinuity.Bootstrap.class, () -> mock(RedisAdmissionContinuity.Bootstrap.class))
                .withBean(StatefulRedisConnection.class, () -> mock(StatefulRedisConnection.class, RETURNS_DEEP_STUBS))
                .withPropertyValues(settings);
    }
}
