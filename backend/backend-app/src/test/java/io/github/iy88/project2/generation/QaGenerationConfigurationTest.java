package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationIntake;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationTimeoutScanner;
import io.github.iy88.project2.qa.generation.GenerationWorker;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.generation.QaStagePayloadCleanup;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteRegistry;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class QaGenerationConfigurationTest {
    private final QaGenerationConfiguration configuration = new QaGenerationConfiguration();
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository modelStages =
            mock(QaGenerationModelStageRepository.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);

    @Test
    void workerBeansFailFastWithoutRequiredDependencies() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        assertThatThrownBy(() -> configuration.generationStreamPort(
                beans.getBeanProvider(StreamWriter.class), generations,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaPorts.ContentReader.class),
                beans.getBeanProvider(QaPorts.UsageProjection.class),
                mock(GenerationCompletionReceipt.Reader.class),
                beans.getBeanProvider(QaPorts.ContextMeter.class),
                beans.getBeanProvider(QaPorts.LlmTracePort.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("StreamWriter");
        assertThatThrownBy(() -> configuration.generationWorker(
                beans.getBeanProvider(TransactionRunner.class), generations, contexts, modelStages,
                outbox, beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(GenerationStreamPort.class),
                beans.getBeanProvider(Clock.class), new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TransactionRunner");
        assertThatThrownBy(() -> configuration.generationTimeoutScanner(
                beans.getBeanProvider(GenerationWorker.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GenerationWorker");
    }

    @Test
    void realDependenciesWireWorkerStreamPortAndTimeoutScanner() {
        StreamWriter writer = mock(StreamWriter.class);
        TransactionRunner transactions = java.util.function.Supplier::get;
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T00:00:00Z"), ZoneOffset.UTC);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("writer", writer);
        beans.addBean("mutations", mutations);
        beans.addBean("transactions", transactions);
        beans.addBean("clock", clock);
        beans.addBean("content", mock(QaPorts.ContentReader.class));
        beans.addBean("trace", mock(QaPorts.LlmTracePort.class));
        beans.addBean("usage", mock(QaPorts.UsageProjection.class));
        beans.addBean("contextMeter", mock(QaPorts.ContextMeter.class));
        GenerationStreamPort adapter = configuration.generationStreamPort(
                beans.getBeanProvider(StreamWriter.class), generations,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaPorts.ContentReader.class),
                beans.getBeanProvider(QaPorts.UsageProjection.class),
                mock(GenerationCompletionReceipt.Reader.class),
                beans.getBeanProvider(QaPorts.ContextMeter.class),
                beans.getBeanProvider(QaPorts.LlmTracePort.class));
        assertThat(adapter).isNotNull();
        beans.addBean("streamPort", adapter);
        GenerationWorker worker = configuration.generationWorker(
                beans.getBeanProvider(TransactionRunner.class), generations, contexts, modelStages, outbox,
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(GenerationStreamPort.class), beans.getBeanProvider(Clock.class),
                new MockEnvironment().withProperty("QA_GENERATION_DEADLINE_MS", "180000")
                        .withProperty("MODEL_MAX_ATTEMPTS", "1"));
        assertThat(worker).isNotNull();
        beans.addBean("worker", worker);
        assertThat(configuration.generationTimeoutScanner(beans.getBeanProvider(GenerationWorker.class)))
                .isInstanceOf(GenerationTimeoutScanner.class);
    }

    @Test
    void qaRoutesAreContributedToTheSingleSchedulerRegistry() {
        var topology = new QaGenerationTopology(2);
        var contributor = new QaGenerationOutboxRouteContributor(topology);

        assertThat(contributor.routes()).hasSize(16)
                .contains(new OutboxRoute("project2.task", "qa.title.0"))
                .contains(new OutboxRoute("project2.task", "qa.generation.1"))
                .contains(new OutboxRoute("project2.task", "model.rerank.0"))
                .contains(new OutboxRoute("project2.event", "qa.question-accepted.statistics.1"));

        var registry = SchedulerOutboxRouteRegistry.withContributors(List.of(contributor));
        assertThat(registry.routes()).hasSize(28)
                .containsAll(SchedulerOutboxRouteRegistry.BASELINE_ROUTES)
                .containsAll(contributor.routes());
    }

    @Test
    void roleSpecificBeansStayOnTheirRoles() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T00:00:00Z"), ZoneOffset.UTC);
        var runner = new ApplicationContextRunner()
                .withBean(jakarta.persistence.EntityManager.class, () -> mock(jakarta.persistence.EntityManager.class))
                .withUserConfiguration(QaGenerationConfiguration.class)
                .withBean(OutboxStore.class, () -> mock(OutboxStore.class))
                .withBean(RuntimeStateStore.class, () -> mock(RuntimeStateStore.class))
                .withBean(QaGenerationRepository.class, () -> mock(QaGenerationRepository.class))
                .withBean(QaGenerationContextRepository.class, () -> mock(QaGenerationContextRepository.class))
                .withBean(QaGenerationModelStageRepository.class, () -> mock(QaGenerationModelStageRepository.class))
                .withBean(GenerationCompletionReceipt.Reader.class,
                        () -> mock(GenerationCompletionReceipt.Reader.class))
                .withBean(StreamWriter.class, () -> mock(StreamWriter.class))
                .withBean(QaPorts.QaMutationPort.class, () -> mock(QaPorts.QaMutationPort.class))
                .withBean(QaPorts.ContentReader.class, () -> mock(QaPorts.ContentReader.class))
                .withBean(QaPorts.LlmTracePort.class, () -> mock(QaPorts.LlmTracePort.class))
                .withBean(QaPorts.UsageProjection.class, () -> mock(QaPorts.UsageProjection.class))
                .withBean(QaPorts.ContextMeter.class, () -> mock(QaPorts.ContextMeter.class))
                .withBean(TransactionRunner.class, () -> mock(TransactionRunner.class))
                .withBean(QaGenerationOptions.Policy.class, QaGenerationOptions.Policy::dashScopeVerified)
                .withBean(Clock.class, () -> clock)
                .withPropertyValues("QA_MQ_SHARD_COUNT=2", "QA_GENERATION_DEADLINE_MS=180000", "MODEL_MAX_ATTEMPTS=1");

        runner.withPropertyValues("APP_ROLE=api").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(QaGenerationTopology.class);
            assertThat(context).hasSingleBean(QaPorts.ActivityRouter.class);
            assertThat(context).hasSingleBean(GenerationIntake.class);
            assertThat(context).hasSingleBean(QaPorts.FrozenGenerationReader.class);
            assertThat(context).hasSingleBean(QaStagePayloadCleanup.class);
            assertThat(context).doesNotHaveBean(GenerationWorker.class);
            assertThat(context).doesNotHaveBean(GenerationStreamPort.class);
        });
        runner.withPropertyValues("APP_ROLE=scheduler").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(SchedulerOutboxRouteContributor.class);
            assertThat(context).hasSingleBean(QaPorts.FrozenGenerationReader.class);
            assertThat(context).doesNotHaveBean(GenerationIntake.class);
            assertThat(context).doesNotHaveBean(QaPorts.ActivityRouter.class);
            assertThat(context).doesNotHaveBean(GenerationWorker.class);
        });
        runner.withPropertyValues("APP_ROLE=worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(GenerationStreamPort.class);
            assertThat(context).hasSingleBean(GenerationWorker.class);
            assertThat(context).hasSingleBean(GenerationTimeoutScanner.class);
            assertThat(context).hasSingleBean(QaPorts.FrozenGenerationReader.class);
            assertThat(context).doesNotHaveBean(GenerationIntake.class);
            assertThat(context).doesNotHaveBean(QaPorts.ActivityRouter.class);
        });
        new ApplicationContextRunner()
                .withUserConfiguration(QaGenerationConfiguration.class)
                .withBean(OutboxStore.class, () -> mock(OutboxStore.class))
                .withBean(RuntimeStateStore.class, () -> mock(RuntimeStateStore.class))
                .withBean(QaGenerationRepository.class, () -> mock(QaGenerationRepository.class))
                .withBean(QaGenerationContextRepository.class, () -> mock(QaGenerationContextRepository.class))
                .withBean(QaGenerationModelStageRepository.class, () -> mock(QaGenerationModelStageRepository.class))
                .withBean(GenerationCompletionReceipt.Reader.class,
                        () -> mock(GenerationCompletionReceipt.Reader.class))
                .withPropertyValues("QA_MQ_SHARD_COUNT=2", "APP_ROLE=worker")
                .run(context -> assertThat(context).hasFailed());
    }
}
