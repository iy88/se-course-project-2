package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationStreamPublisher;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.call.QaCallConfiguration;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class QaStageConfigurationTest {
    private final QaStageConfiguration configuration = new QaStageConfiguration();
    private final PlatformTransactionManager transactionManager =
            mock(PlatformTransactionManager.class);

    @Test
    void failsStartupWhenAnyRequiredWorkerDependencyIsMissing() {
        List<Class<?>> required = List.of(
                RagPipeline.class,
                QaPorts.QaReadPort.class,
                QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class,
                QaGenerationRepository.class,
                QaGenerationContextRepository.class,
                QaGenerationModelStageRepository.class,
                QaModelCalls.class,
                GenerationProvider.class,
                EmbeddingService.class,
                EvidenceSearchPort.class,
                MaterialSourcePorts.class,
                QaAnswerBasisReader.class,
                StreamWriter.class,
                StreamBatchPolicy.class,
                GenerationStreamPort.class,
                GenerationOutbox.class,
                QaModelCallGateway.class,
                QaPorts.LlmTracePort.class,
                QaPorts.OutputMessageStore.class);

        for (Class<?> missing : required) {
            assertThatThrownBy(() -> handler(beansWithAllExcept(missing), validEnvironment()))
                    .as("missing " + missing.getSimpleName())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(missing.getSimpleName());
        }
        assertThatThrownBy(() -> handler(beansWithAllExcept(Object.class), new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DASHSCOPE_GENERAL_MODEL");
    }

    @Test
    void workerRoleContextRequiresAllPortsWhileApiRoleDoesNotLoadWorkerBeans() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(QaStageConfiguration.class)
                .withPropertyValues("APP_ROLE=api")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ModelStageHandler.class);
                });
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(QaStageConfiguration.class)
                .withBean(PlatformTransactionManager.class, () -> transactionManager)
                .withPropertyValues("APP_ROLE=worker")
                .withPropertyValues(
                        "DASHSCOPE_GENERAL_MODEL=qwen3.8-flash",
                        "DASHSCOPE_RERANKER_MODEL=rerank-test",
                        "MODEL_MAX_ATTEMPTS=1",
                        "LLM_CONTEXT_LIMIT_TOKENS=32000",
                        "LLM_INPUT_LIMIT_TOKENS=24000",
                        "LLM_MAX_OUTPUT_TOKENS=4000",
                        "LLM_VERIFIED_IMAGE_TOKEN_BOUND=2562",
                        "LLM_THINKING_INPUT_LIMIT_TOKENS=24000",
                        "QA_PLAN_MAX_SUBQUERIES=4",
                        "QA_PLAN_MAX_INPUT_TOKENS=2048",
                        "QA_PLAN_MAX_OUTPUT_TOKENS=256",
                        "QA_PLAN_TIMEOUT_MS=15000",
                        "QA_RERANK_MIN_SCORE=0.60",
                        "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED=false",
                        "QA_HISTORY_VECTOR_WEIGHT=0.0",
                        "APP_LLM_QUOTA_PRICING_VERSION=price-test");
        for (Class<?> type : List.of(
                RagPipeline.class, QaPorts.QaReadPort.class, QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class, QaGenerationRepository.class,
                QaGenerationContextRepository.class, QaGenerationModelStageRepository.class,
                QaModelCalls.class, GenerationProvider.class, EmbeddingService.class,
                EvidenceSearchPort.class, MaterialSourcePorts.class, QaAnswerBasisReader.class, StreamWriter.class,
                StreamBatchPolicy.class, GenerationStreamPort.class, GenerationOutbox.class,
                QaModelCallGateway.class, QaPorts.LlmTracePort.class,
                QaPorts.OutputMessageStore.class)) {
            runner = withMockBean(runner, type);
        }
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ModelStageHandler.class);
        });
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(QaStageConfiguration.class)
                .withPropertyValues("APP_ROLE=worker")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void wiresWorkerWhenAllPortsExistAndClockIsOptional() {
        assertThat(handler(beansWithAllExcept(Object.class), validEnvironment()))
                .isInstanceOf(QaModelStageWorker.class);
        assertThat(handler(beansWithAllExcept(Clock.class), validEnvironment()))
                .isInstanceOf(QaModelStageWorker.class);
    }

    @Test
    void callConfigurationProvidesSingleTracedGatewayOnlyToWorkerRole() {
        callConfigurationRunner(null, "worker").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(QaLlmTrace.class);
            assertThat(context).hasSingleBean(QaPorts.LlmTracePort.class);
            assertThat(context).hasSingleBean(QaModelCallGateway.class);
            Object gateway = context.getBean(QaModelCallGateway.class);
            Field traceField = QaModelCallGateway.class.getDeclaredField("trace");
            traceField.setAccessible(true);
            Object traceFacade = traceField.get(gateway);
            assertThat(traceFacade).isNotNull();
            Field delegateField = traceFacade.getClass().getDeclaredField("trace");
            delegateField.setAccessible(true);
            assertThat(delegateField.get(traceFacade)).isSameAs(context.getBean(QaLlmTrace.class));
        });
        for (String role : List.of("api", "scheduler")) {
            new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                    .withUserConfiguration(QaCallConfiguration.class)
                    .withPropertyValues("APP_ROLE=" + role)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).doesNotHaveBean(QaLlmTrace.class);
                        assertThat(context).doesNotHaveBean(QaModelCallGateway.class);
                    });
        }
        for (Class<?> missing : List.of(GenerationProvider.class, QaModelCalls.class,
                EntityManager.class, PlatformTransactionManager.class)) {
            callConfigurationRunner(missing, "worker").run(context -> {
                assertThat(context).as("missing " + missing.getSimpleName()).hasFailed();
            });
        }
    }

    @Test
    void workerContextUsesOneTracedGatewayFromCallConfiguration() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(QaStageConfiguration.class, QaCallConfiguration.class)
                .withPropertyValues("APP_ROLE=worker")
                .withPropertyValues(validEnvironmentProperties())
                .withBean(EntityManager.class, () -> mock(EntityManager.class))
                .withBean(PlatformTransactionManager.class, () -> transactionManager);
        for (Class<?> type : List.of(
                RagPipeline.class, QaPorts.QaReadPort.class, QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class, QaGenerationRepository.class,
                QaGenerationContextRepository.class, QaGenerationModelStageRepository.class,
                QaModelCalls.class, GenerationProvider.class, EmbeddingService.class,
                EvidenceSearchPort.class, MaterialSourcePorts.class, QaAnswerBasisReader.class, StreamWriter.class,
                StreamBatchPolicy.class, GenerationStreamPort.class, GenerationOutbox.class,
                QaPorts.OutputMessageStore.class)) {
            runner = withMockBean(runner, type);
        }
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(ModelStageHandler.class);
            assertThat(context).hasSingleBean(QaModelCallGateway.class);
            assertThat(context).hasSingleBean(QaLlmTrace.class);
            assertThat(context).hasSingleBean(QaPorts.LlmTracePort.class);
        });
    }

    @Test
    void rejectsMissingOrInvalidBridgeConfigurationOncePortsArePresent() {
        StaticListableBeanFactory beans = beansWithAllExcept(Object.class);

        MockEnvironment missingReranker = validEnvironment();
        missingReranker.setProperty("DASHSCOPE_RERANKER_MODEL", " ");
        assertThatThrownBy(() -> handler(beans, missingReranker))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DASHSCOPE_RERANKER_MODEL");

        MockEnvironment invalidLimit = validEnvironment();
        invalidLimit.setProperty("LLM_INPUT_LIMIT_TOKENS", "0");
        assertThatThrownBy(() -> handler(beans, invalidLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_INPUT_LIMIT_TOKENS");

        MockEnvironment nonNumericLimit = validEnvironment();
        nonNumericLimit.setProperty("LLM_CONTEXT_LIMIT_TOKENS", "many");
        assertThatThrownBy(() -> handler(beans, nonNumericLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_CONTEXT_LIMIT_TOKENS");

        MockEnvironment missingOutputLimit = validEnvironment();
        missingOutputLimit.setProperty("LLM_MAX_OUTPUT_TOKENS", "");
        assertThatThrownBy(() -> handler(beans, missingOutputLimit))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_MAX_OUTPUT_TOKENS");
    }

    @Test
    void finalAggregatePublishesMissingChannelsOnceWithoutProviderDuplicates() {
        GenerationProvider.GenerationResult reply = new GenerationProvider.GenerationResult(
                "provider-request", "stop", GenerationProvider.Usage.EMPTY, "answer body", "thought");

        assertThat(completionDeltas(reply, false, false))
                .extracting(StreamEvents.Delta::channel, StreamEvents.Delta::textAppend)
                .containsExactly(tuple("THINKING", "thought"), tuple("CONTENT", "answer body"));
        assertThat(completionDeltas(reply, true, false))
                .extracting(StreamEvents.Delta::channel, StreamEvents.Delta::textAppend)
                .containsExactly(tuple("THINKING", "thought"));
        assertThat(completionDeltas(reply, false, true))
                .extracting(StreamEvents.Delta::channel, StreamEvents.Delta::textAppend)
                .containsExactly(tuple("CONTENT", "answer body"));
        assertThat(completionDeltas(reply, true, true)).isEmpty();
    }

    private static List<StreamEvents.Delta> completionDeltas(
            GenerationProvider.GenerationResult reply, boolean contentSeen, boolean thinkingSeen) {
        StreamWriter writer = mock(StreamWriter.class);
        AtomicLong sequence = new AtomicLong();
        when(writer.sources(any(), any())).thenAnswer(invocation -> {
            long value = sequence.incrementAndGet();
            return new StreamWriter.WriteResult(value, value, value, false);
        });
        when(writer.delta(any(), any())).thenAnswer(invocation -> {
            long value = sequence.incrementAndGet();
            return new StreamWriter.WriteResult(value, value, value, false);
        });
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(writer,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1L, 0L,
                Instant.parse("2026-12-20T00:00:00Z").plusSeconds(60),
                new StreamBatchPolicy(10_000, 10_000, 100),
                Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC), List.of());
        publisher.publishSources(List.of(), java.util.Map.of());
        QaStageExecution.publishFinalAggregate(publisher, reply, contentSeen, thinkingSeen);
        publisher.flush();
        ArgumentCaptor<StreamEvents.Delta> captor =
                ArgumentCaptor.forClass(StreamEvents.Delta.class);
        verify(writer, atLeast(0)).delta(any(), captor.capture());
        return captor.getAllValues();
    }

    private ModelStageHandler handler(StaticListableBeanFactory beans, Environment environment) {
        return configuration.qaModelStageHandler(
                beans.getBeanProvider(RagPipeline.class),
                beans.getBeanProvider(QaPorts.QaReadPort.class),
                beans.getBeanProvider(QaPorts.DependencyAccess.class),
                beans.getBeanProvider(QaPorts.QaMutationPort.class),
                beans.getBeanProvider(QaGenerationRepository.class),
                beans.getBeanProvider(QaGenerationContextRepository.class),
                beans.getBeanProvider(QaGenerationModelStageRepository.class),
                beans.getBeanProvider(QaModelCalls.class),
                beans.getBeanProvider(GenerationProvider.class),
                beans.getBeanProvider(EmbeddingService.class),
                beans.getBeanProvider(EvidenceSearchPort.class),
                beans.getBeanProvider(MaterialSourcePorts.class),
                beans.getBeanProvider(QaAnswerBasisReader.class),
                beans.getBeanProvider(StreamWriter.class),
                beans.getBeanProvider(StreamBatchPolicy.class),
                beans.getBeanProvider(GenerationStreamPort.class),
                beans.getBeanProvider(GenerationOutbox.class),
                beans.getBeanProvider(QaModelCallGateway.class),
                beans.getBeanProvider(QaPorts.LlmTracePort.class),
                beans.getBeanProvider(QaPorts.OutputMessageStore.class),
                beans.getBeanProvider(Clock.class),
                transactionManager,
                environment);
    }

    private static <T> org.springframework.boot.test.context.runner.ApplicationContextRunner
            withMockBean(org.springframework.boot.test.context.runner.ApplicationContextRunner runner,
                    Class<T> type) {
        return runner.withBean(type, () -> mock(type));
    }

    private static org.springframework.boot.test.context.runner.ApplicationContextRunner
            callConfigurationRunner(Class<?> missing, String role) {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(QaCallConfiguration.class)
                .withPropertyValues("APP_ROLE=" + role)
                .withPropertyValues(validEnvironmentProperties());
        if (missing != EntityManager.class) {
            runner = runner.withBean(EntityManager.class, () -> mock(EntityManager.class));
        }
        if (missing != PlatformTransactionManager.class) {
            runner = runner.withBean(PlatformTransactionManager.class,
                    () -> mock(PlatformTransactionManager.class));
        }
        if (missing != GenerationProvider.class) {
            runner = withMockBean(runner, GenerationProvider.class);
        }
        if (missing != QaModelCalls.class) {
            runner = withMockBean(runner, QaModelCalls.class);
        }
        return runner;
    }

    private static String[] validEnvironmentProperties() {
        return new String[] {
                "DASHSCOPE_GENERAL_MODEL=qwen3.8-flash",
                "DASHSCOPE_RERANKER_MODEL=rerank-test",
                "MODEL_MAX_ATTEMPTS=1",
                "LLM_CONTEXT_LIMIT_TOKENS=32000",
                "LLM_INPUT_LIMIT_TOKENS=24000",
                "LLM_MAX_OUTPUT_TOKENS=4000",
                "LLM_VERIFIED_IMAGE_TOKEN_BOUND=2562",
                "LLM_THINKING_INPUT_LIMIT_TOKENS=24000",
                "QA_PLAN_MAX_SUBQUERIES=4",
                "QA_PLAN_MAX_INPUT_TOKENS=2048",
                "QA_PLAN_MAX_OUTPUT_TOKENS=256",
                "QA_PLAN_TIMEOUT_MS=15000",
                "QA_RERANK_MIN_SCORE=0.60",
                "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED=false",
                "QA_HISTORY_VECTOR_WEIGHT=0.0",
                "APP_LLM_QUOTA_PRICING_VERSION=price-test"
        };
    }

    private static StaticListableBeanFactory beansWithAllExcept(Class<?> missing) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        for (Class<?> type : java.util.List.of(
                RagPipeline.class,
                QaPorts.QaReadPort.class,
                QaPorts.DependencyAccess.class,
                QaPorts.QaMutationPort.class,
                QaGenerationRepository.class,
                QaGenerationContextRepository.class,
                QaGenerationModelStageRepository.class,
                QaModelCalls.class,
                GenerationProvider.class,
                EmbeddingService.class,
                EvidenceSearchPort.class,
                MaterialSourcePorts.class,
                QaAnswerBasisReader.class,
                StreamWriter.class,
                StreamBatchPolicy.class,
                GenerationStreamPort.class,
                GenerationOutbox.class,
                QaModelCallGateway.class,
                QaPorts.LlmTracePort.class,
                QaPorts.OutputMessageStore.class)) {
            if (type != missing) {
                beans.addBean(type.getName(), mock(type));
            }
        }
        if (missing != Clock.class) {
            beans.addBean("clocks",
                    Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC));
        }
        return beans;
    }

    private static MockEnvironment validEnvironment() {
        return new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank-test")
                .withProperty("MODEL_MAX_ATTEMPTS", "1")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "32000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "4000")
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562")
                .withProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("QA_PLAN_MAX_SUBQUERIES", "4")
                .withProperty("QA_PLAN_MAX_INPUT_TOKENS", "2048")
                .withProperty("QA_PLAN_MAX_OUTPUT_TOKENS", "256")
                .withProperty("QA_PLAN_TIMEOUT_MS", "15000")
                .withProperty("QA_RERANK_MIN_SCORE", "0.60")
                .withProperty("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "false")
                .withProperty("QA_HISTORY_VECTOR_WEIGHT", "0.0")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-test");
    }
}
