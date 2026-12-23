package io.github.iy88.project2.search;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.llm.DashScopeTextEmbeddingModel;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.redis.RedisAdmissionContinuity;
import io.github.iy88.project2.search.admission.EmbeddingAdmissionSettings;
import io.github.iy88.project2.search.admission.RedisEmbeddingAdmission;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.JpaModelCallRepository;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import io.github.iy88.project2.search.embedding.ModelUsageService;
import io.github.iy88.project2.search.evidence.EvidenceSnapshotStore;
import io.github.iy88.project2.search.evidence.JdbcEvidenceSnapshotStore;
import io.github.iy88.project2.search.index.GenerationRollover;
import io.github.iy88.project2.search.index.GenerationRolloverStore;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexExecutor;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.search.index.IndexWakeSignal;
import io.github.iy88.project2.search.index.IndexWorkScheduler;
import io.github.iy88.project2.search.index.IndexWorker;
import io.github.iy88.project2.search.index.ProjectionWriter;
import io.github.iy88.project2.search.index.SemanticVectorSource;
import io.github.iy88.project2.search.index.SnapshotStore;
import io.github.iy88.project2.search.query.CourseDiscoveryService;
import io.github.iy88.project2.search.query.CourseSearchService;
import io.github.iy88.project2.search.query.EvidenceSearchService;
import io.github.iy88.project2.search.query.RedisSearchSnapshotStore;
import io.github.iy88.project2.search.query.SearchSnapshotStore;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;

@Configuration(proxyBeanMethods = false)
public class SearchInfrastructureConfiguration {

    @Bean
    Clock searchClock() {
        return Clock.systemUTC();
    }

    @Bean
    ModelCallRepository modelCallRepository(jakarta.persistence.EntityManager entities) {
        return new JpaModelCallRepository(entities);
    }

    @Bean
    ModelUsageService modelUsageService(ModelCallRepository repository) {
        return new ModelUsageService(repository);
    }

    @Bean
    IndexExecutionStore indexExecutionStore(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
            ObjectProvider<IndexWorkScheduler> scheduler, ApplicationEventPublisher events) {
        IndexWorkScheduler available = scheduler.getIfAvailable();
        return new IndexExecutionStore(jdbc, clock, runtime,
                available == null ? IndexWakeSignal.NONE : available, events);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    IndexWorkScheduler indexWorkScheduler(Clock clock) {
        return new IndexWorkScheduler(clock);
    }

    @Bean
    IndexGenerationStore indexGenerationStore(JdbcTemplate jdbc) {
        return new IndexGenerationStore(jdbc);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    SnapshotStore snapshotStore(JdbcTemplate jdbc) {
        return new SnapshotStore(jdbc);
    }

    @Bean
    SemanticVectorSource semanticVectorSource(JdbcTemplate jdbc, RuntimeStateStore runtime,
            IndexGenerationStore generations, SemanticCourseCatalogPort courses, IndexExecutionStore scopes) {
        return new SemanticVectorSource(jdbc, runtime, generations, courses, scopes);
    }

    @Bean
    EvidenceSnapshotStore evidenceSnapshotStore(JdbcTemplate jdbc) {
        return new JdbcEvidenceSnapshotStore(jdbc);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    ProjectionWriter projectionWriter(SearchProjection projection) {
        return new ProjectionWriter(projection);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    IndexExecutor indexExecutor(CoursePorts courses, MaterialPorts materials, EmbeddingService embeddings,
            IndexGenerationStore generations,
            SnapshotStore snapshots, ProjectionWriter writer, IndexExecutionStore store) {
        return new IndexExecutor(courses, materials, embeddings, generations, snapshots, writer, store);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationRolloverStore generationRolloverStore(JdbcTemplate jdbc, IndexGenerationStore generations,
            RuntimeStateStore runtime, @Nullable SemanticEventOutbox semanticEvents) {
        return new GenerationRolloverStore(jdbc, generations, runtime, semanticEvents);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    GenerationRollover generationRollover(JdbcTemplate jdbc, GenerationRolloverStore store,
            IndexGenerationStore generations, IndexExecutor executor, SearchProjection projection,
            EmbeddingService embeddings, RuntimeStateStore runtime) {
        return new GenerationRollover(jdbc, store, generations, executor, projection, embeddings, runtime);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    IndexWorker indexWorker(IndexExecutionStore store, IndexExecutor executor,
            SearchProjection projections, IndexGenerationStore generations,
            IndexWorkScheduler scheduler, Clock clock) {
        return new IndexWorker(store, executor, projections, generations, scheduler, clock);
    }

    @Bean
    @ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
    EmbeddingReservationRecovery embeddingReservationRecovery(ModelCallRepository repository,
            ObjectProvider<ModelBudgetPort> budget) {
        return new EmbeddingReservationRecovery(repository, budget);
    }

    @Bean
    CourseSearchService courseSearchService(CoursePorts courses, MaterialPorts materials,
            EmbeddingService embeddings,
            SearchProjection projection, IndexExecutionStore scopes,
            IndexGenerationStore generations, SearchSnapshotStore snapshots) {
        return new CourseSearchService(courses, materials, embeddings, projection, scopes, generations, snapshots,
                scopes::indexRevision);
    }

    @Bean
    EvidenceSearchPort evidenceSearchPort(CoursePorts courses, MaterialPorts materials,
            SearchProjection projection, IndexGenerationStore generations, IndexExecutionStore scopes,
            EvidenceSnapshotStore snapshots) {
        return new EvidenceSearchService(courses, materials, projection, generations, scopes, snapshots);
    }

    @Bean
    SearchSnapshotStore searchSnapshotStore(StatefulRedisConnection<String, String> connection,
            Environment environment) {
        return new RedisSearchSnapshotStore(connection.sync(), required(environment, "REDIS_NAMESPACE"));
    }

    @Bean
    CourseDiscoveryService courseDiscoveryService(CoursePorts courses, LearningPorts.CourseCounts counts) {
        return new CourseDiscoveryService(courses, counts);
    }

    @Bean
    EmbeddingSettings embeddingSettings(Environment environment) {
        int dimensions = integer(environment, "EMBEDDING_DIMENSIONS");
        int timeout = integer(environment, "EMBEDDING_CALL_TIMEOUT_MS");
        return EmbeddingSettings.derive(required(environment, "DASHSCOPE_EMBEDDING_MODEL"), dimensions, timeout,
                required(environment, "ELASTICSEARCH_INDEX_PREFIX"));
    }

    @Bean
    TextEmbeddingModel textEmbeddingModel(Environment environment, EmbeddingSettings settings) {
        return new DashScopeTextEmbeddingModel(required(environment, "DASHSCOPE_BASE_URL"),
                required(environment, "DASHSCOPE_API_KEY"), settings.callTimeoutMillis());
    }

    @Bean
    EmbeddingAdmissionPort embeddingAdmission(EmbeddingSettings settings,
            StatefulRedisConnection<String, String> connection, Environment environment,
            RedisAdmissionContinuity.Bootstrap bootstrap) {
        String namespace = required(environment, "REDIS_NAMESPACE");
        var admission = new EmbeddingAdmissionSettings(required(environment, "EMBEDDING_QUOTA_GROUP"),
                integer(environment, "EMBEDDING_REQUESTS_PER_MINUTE"),
                longInteger(environment, "EMBEDDING_INPUT_UNITS_PER_MINUTE"),
                integer(environment, "EMBEDDING_MAX_IN_FLIGHT"), settings.callTimeoutMillis());
        var limiter = new RedisEmbeddingAdmission(connection.sync(), namespace, admission);
        limiter.initialize(bootstrap);
        return limiter;
    }

    @Bean
    EmbeddingService embeddingService(TextEmbeddingModel model, EmbeddingAdmissionPort admission,
            ModelCallRepository calls, EmbeddingSettings settings, Clock clock,
            ObjectProvider<ModelBudgetPort> budget) {
        ModelBudgetPort configured = budget.getIfAvailable();
        return configured == null ? new EmbeddingService(model, admission, calls, settings, clock)
                : new EmbeddingService(model, admission, calls, settings, clock, configured);
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }

    private static int integer(Environment environment, String key) {
        String value = required(environment, key);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }

    private static long longInteger(Environment environment, String key) {
        String value = required(environment, key);
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
    }
}
